# -*- coding: utf-8 -*-
"""隐雾 Mist 真机自动化编排（构建 → 安装 → 启动 → Maestro flow → 日志/崩溃断言 → 失败取证）。

用法（在项目根目录执行）：
    python module/dev.py check
    python module/dev.py run red_panel_smoke --build --install
    python module/dev.py run all --install
    python module/dev.py watch red_panel_smoke
    python module/dev.py logs -n 60

约定：
  * Maestro 装在 E:/maestro（可用环境变量 RG_MAESTRO 覆盖），helper APK 由 root 预装，
    跑的时候必须带 --no-reinstall-driver（MIUI 拦 adb install，见 docs/AUTOMATION.md）。
  * HyperOS 上 Maestro 的 longPressOn/swipe 走 dadb shell 会卡死，所以宿主长按唤出面板
    这一步由本脚本用 adb shell input swipe 注入；flow 本身只做语义点击与断言。
  * 只依赖 Python 标准库。
"""
import argparse
import datetime
import json
import os
import re
import shlex
import shutil
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MODULE = ROOT / "module"
FLOWS = MODULE / "flows"
OUT = ROOT / "out"
EVIDENCE = ROOT / "_tmp" / "evidence"

HOST_PKG = "com.phoenix.read"
HOST_LOG = "/sdcard/Android/data/com.phoenix.read/files/rgtools_log.txt"
HOST_CRASH = "/sdcard/Android/data/com.phoenix.read/files/rgtools_crash.txt"
APP_PKG = "com.aloi.mist"
APP_ACT = "com.aloi.mist/com.aloi.mist.MainActivity"
DRIVER_PKG = "dev.mobile.maestro"
SERVER_PKG = "dev.mobile.maestro.test"
REMOTE_APK = "/data/local/tmp/mist_dev.apk"
SMALL_TIMEOUT = 30
DEFAULT_FLOW_TIMEOUT = 150


def _first_existing(*paths):
    for p in paths:
        if p and Path(p).exists():
            return str(p)
    return None


ADB = os.environ.get("RG_ADB") or _first_existing(r"D:\platform-tools\adb.exe", r"C:\platform-tools\adb.exe") or shutil.which("adb") or "adb"
MAESTRO = os.environ.get("RG_MAESTRO") or _first_existing(r"E:\maestro\bin\maestro.bat") or shutil.which("maestro") or "maestro"
JAVA_HOME = os.environ.get("JAVA_HOME") or _first_existing(r"C:\Program Files\Eclipse Adoptium\jdk-21.0.12.101-hotspot")
MAESTRO_VENDOR = Path(os.environ.get("RG_MAESTRO_VENDOR") or (Path(MAESTRO).resolve().parent.parent / "vendor"))


# ------------------------------------------------------------------ 基础工具


def run(cmd, timeout=60, env=None, cwd=None):
    """执行命令，返回 (rc, text)。text 先按 utf-8 解，失败按 gbk（Windows 控制台）。
    超时会杀整棵进程树（Windows 上 cmd /c maestro.bat 会派生 java 子进程，只杀 cmd 会让管道挂住）。"""
    e = os.environ.copy()
    if env:
        e.update(env)
    try:
        p = subprocess.Popen(cmd, cwd=cwd, env=e, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    except OSError as ex:
        return 127, str(ex)
    try:
        out, _ = p.communicate(timeout=timeout)
        return p.returncode, _dec(out or b"")
    except subprocess.TimeoutExpired:
        if os.name == "nt":
            subprocess.run(["taskkill", "/F", "/T", "/PID", str(p.pid)],
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        else:
            p.kill()
        try:
            out, _ = p.communicate(timeout=10)
        except Exception:
            out = b""
        return 124, _dec(out or b"") + "\n[TIMEOUT %ss]" % timeout


def _dec(raw):
    if isinstance(raw, str):
        return raw
    for enc in ("utf-8", "gbk"):
        try:
            return raw.decode(enc)
        except UnicodeDecodeError:
            continue
    return raw.decode("utf-8", "replace")


def adb(*args, timeout=SMALL_TIMEOUT):
    return run([ADB, "-s", SERIAL, *args], timeout=timeout)


def sh(cmd, timeout=SMALL_TIMEOUT):
    """adb shell 直接执行（shell 权限）。"""
    return run([ADB, "-s", SERIAL, "shell", cmd], timeout=timeout)


def root_sh(cmd, timeout=SMALL_TIMEOUT):
    """adb shell su -c 执行（root）。"""
    return run([ADB, "-s", SERIAL, "shell", "su -c " + shlex.quote(cmd)], timeout=timeout)


def detect_serial():
    env = os.environ.get("RG_UDID")
    if env:
        return env
    rc, txt = run([ADB, "devices"], timeout=15)
    for line in txt.splitlines()[1:]:
        parts = line.split()
        if len(parts) >= 2 and parts[1] == "device":
            return parts[0]
    return None


SERIAL = detect_serial()


# ------------------------------------------------------------------ 环境检查


def root_stat(path):
    rc, txt = root_sh("stat -c %%s %s 2>/dev/null" % path)
    txt = txt.strip()
    return int(txt) if rc == 0 and txt.isdigit() else 0


def root_tail_from(path, offset, limit=None):
    """读取 path 从 offset 字节之后的新增内容。"""
    cmd = "tail -c +%d %s 2>/dev/null" % (offset + 1, path)
    if limit:
        cmd += " | tail -c %d" % limit
    rc, txt = root_sh(cmd, timeout=20)
    return txt


def screen_size():
    rc, txt = sh("wm size")
    m = re.findall(r"(\d+)x(\d+)", txt or "")
    if m:
        return int(m[-1][0]), int(m[-1][1])
    return 1080, 2400


def installed_version(pkg):
    rc, txt = sh("dumpsys package %s | grep -E 'versionName='" % pkg)
    m = re.search(r"versionName=(\S+)", txt or "")
    return m.group(1) if m else None


def app_processes():
    """返回 [(pid, cmdline)]，需要 root 读 /proc。"""
    script = (
        "for p in /proc/[0-9]*; do "
        "c=$(tr '\\0' ' ' < $p/cmdline 2>/dev/null); "
        "case \"$c\" in *app_process*) echo \"${p#/proc/}|$c\";; esac; done"
    )
    rc, txt = root_sh(script, timeout=20)
    res = []
    for line in (txt or "").splitlines():
        if "|" in line:
            pid, cmd = line.split("|", 1)
            if pid.strip().isdigit():
                res.append((pid.strip(), cmd.strip()))
    return res


def uiautomation_busy():
    rc, txt = sh("dumpsys accessibility | grep -c 'Ui Automation'")
    return (txt or "").strip().isdigit() and int(txt.strip()) > 0


def clear_uiautomation_conflict(verbose=True):
    """HyperOS 上 UiAutomation 单所有者：清掉残留的 Maestro 驱动或抢占它的节点抓取进程。"""
    if not uiautomation_busy():
        return True
    procs = app_processes()
    stale_maestro = [p for p in procs if "MaestroDriverService" in p[1] or "maestro" in p[1]]
    if stale_maestro:
        if verbose:
            print("[preflight] 清理残留 Maestro 驱动进程:", [p[0] for p in stale_maestro])
        sh("am force-stop %s" % DRIVER_PKG)
        time.sleep(1.2)
        if not uiautomation_busy():
            return True
    holders = [p for p in app_processes() if "RootNodeCapture" in p[1] or "hyperdragshare" in p[1]]
    if holders:
        if verbose:
            print("[preflight] 发现抢占 UiAutomation 的节点抓取进程，结束:", [p[0] for p in holders])
        for pid, _cmd in holders:
            root_sh("kill %s" % pid)
        time.sleep(1.0)
    if uiautomation_busy():
        left = app_processes()
        if verbose:
            for pid, cmd in left:
                print("  [holder] %s %s" % (pid, cmd[:120]))
        return False
    return True


def ensure_helpers():
    rc, txt = sh("pm list packages")
    pkgs = set(line.replace("package:", "").strip() for line in (txt or "").splitlines())
    missing = [p for p in (DRIVER_PKG, SERVER_PKG) if p not in pkgs]
    if not missing:
        return []
    apks = {
        DRIVER_PKG: MAESTRO_VENDOR / "maestro-app.apk",
        SERVER_PKG: MAESTRO_VENDOR / "maestro-server.apk",
    }
    notes = []
    for pkg in missing:
        apk = apks[pkg]
        if not apk.is_file():
            notes.append("缺少 %s，且找不到 %s" % (pkg, apk))
            continue
        rc, out = adb("push", str(apk), "/data/local/tmp/%s.apk" % pkg, timeout=60)
        rc, out = root_sh("pm install -r -t /data/local/tmp/%s.apk" % pkg, timeout=90)
        notes.append("安装 %s: %s" % (pkg, out.strip().splitlines()[-1] if out.strip() else rc))
    return notes


def preflight(auto_fix=True):
    """检查运行环境；返回 (ok, problems)。"""
    problems = []
    if not SERIAL:
        return False, ["没有已连接的设备（adb devices 为空）"]
    rc, txt = sh("echo ok")
    if "ok" not in (txt or ""):
        problems.append("设备无响应: %s" % (txt or "").strip()[:80])
    rc, who = root_sh("id")
    if "uid=0" not in (who or ""):
        problems.append("su 不可用（KernelSU 未给 shell 授权？）")
    if not Path(MAESTRO).exists() and not shutil.which(MAESTRO):
        problems.append("Maestro 不存在: %s" % MAESTRO)
    if auto_fix:
        notes = ensure_helpers()
        if notes:
            print("[preflight] " + "; ".join(notes))
        if not clear_uiautomation_conflict():
            problems.append("UiAutomation 被占用且无法清理（见上方 holder）")
    return len(problems) == 0, problems


# ------------------------------------------------------------------ 构建 / 安装 / 启动


def latest_apk():
    apks = sorted(OUT.glob("Mist-*.apk"), key=lambda p: p.stat().st_mtime)
    return apks[-1] if apks else None


def do_build():
    print("[build] python module/build.py")
    rc, txt = run([sys.executable, str(MODULE / "build.py")], timeout=300, cwd=str(ROOT))
    if rc != 0:
        tail = "\n".join(txt.strip().splitlines()[-25:])
        print(tail)
        return False, None
    apk = latest_apk()
    print("[build] OK -> %s" % (apk.name if apk else "未找到产物"))
    return bool(apk), apk


def do_install(apk=None):
    apk = apk or latest_apk()
    if not apk:
        return False
    rc, _ = adb("push", str(apk), REMOTE_APK, timeout=60)
    rc, out = root_sh("pm install -r -t %s" % REMOTE_APK, timeout=120)
    ok = "Success" in (out or "")
    ver = installed_version(APP_PKG)
    print("[install] %s -> %s (设备版本 %s)" % (apk.name, "OK" if ok else "FAIL", ver))
    if not ok:
        print((out or "").strip()[-400:])
    return ok


def wait_host_ready(before_size, timeout=30):
    """等宿主冷启动到首页：模块日志里出现主页面扫描标记 wm@MainFragmentActivity 才算就绪。"""
    deadline = time.time() + timeout
    while time.time() < deadline:
        new = root_tail_from(HOST_LOG, before_size, limit=8000)
        if re.search(r"\d+ wm@MainFragmentActivity", new or ""):
            time.sleep(1.2)
            return True
        time.sleep(0.8)
    return False


def top_activity():
    rc, txt = sh("dumpsys activity activities | grep -m1 topResumedActivity")
    return (txt or "").strip()


def wake_screen():
    """确保屏幕点亮且无锁屏（熄屏时 input 手势不生效，Maestro 也会卡在取界面树）。"""
    rc, txt = sh("dumpsys power | grep -m1 'mWakefulness='")
    if "Awake" in (txt or ""):
        return
    sh("input keyevent 224")
    time.sleep(0.9)
    sh("wm dismiss-keyguard")
    time.sleep(0.6)


def open_panel():
    """长按底部「首页」tab 中心唤出面板（顶部中央会触发宿主文本选词浮条，不选用）。"""
    w, h = screen_size()
    x, y = int(w * 0.18), int(h * 0.955)
    for attempt in range(1, 3):
        wake_screen()
        before = root_stat(HOST_LOG)
        sh("input swipe %d %d %d %d 800" % (x, y, x, y))
        deadline = time.time() + 4.5
        while time.time() < deadline:
            time.sleep(0.4)
            if "panel: shown" in root_tail_from(HOST_LOG, before, limit=4000):
                time.sleep(0.4)
                return True
        time.sleep(0.4)
    print("[panel] 警告: 长按底部「首页」未检测到面板出现")
    return False


def launch_host(open_panel_flag=True):
    """启动宿主并（默认）唤出隐雾面板。参数名避开模块级 open_panel 函数。"""
    for attempt in range(1, 4):
        wake_screen()
        before = root_stat(HOST_LOG)
        sh("am force-stop %s" % HOST_PKG)
        time.sleep(0.6)
        sh("monkey -p %s -c android.intent.category.LAUNCHER 1" % HOST_PKG)
        ready = wait_host_ready(before)
        top = top_activity()
        if HOST_PKG in top:
            break
        # 前台被别的应用（用户操作/投屏）切走时重试，不盲跑
        print("[launch] 前台不是宿主（%s），重试 %d/3" % (top[-60:], attempt))
        time.sleep(1.5)
    else:
        print("[launch] 警告: 连续 3 次未把宿主拉到前台")
    if not ready:
        print("[launch] 警告: 28s 内未见宿主主页就绪，继续按已启动处理")
    if open_panel_flag:
        open_panel()


def launch_app():
    wake_screen()
    sh("am force-stop %s" % APP_PKG)
    time.sleep(0.4)
    sh("am start -n %s" % APP_ACT)
    time.sleep(1.8)


def flow_app_id(path):
    try:
        for line in Path(path).read_text(encoding="utf-8").splitlines():
            if line.strip() == "---":
                break
            m = re.match(r"\s*appId:\s*(\S+)", line)
            if m:
                return m.group(1)
    except OSError:
        pass
    return ""


def maestro_env():
    env = {
        "MAESTRO_CLI_ANALYSIS_NOTIFICATION_DISABLED": "true",
        "MAESTRO_CLI_NO_ANALYTICS": "true",
        "MAESTRO_CLI_UPDATE_CHECK_DISABLED": "true",
    }
    if JAVA_HOME:
        env["JAVA_HOME"] = JAVA_HOME
    return env


def run_maestro_test(flow_path, timeout):
    cmd = [MAESTRO, "--udid", SERIAL, "test", str(flow_path), "--no-reinstall-driver", "--no-ansi"]
    if os.name == "nt" and MAESTRO.lower().endswith((".bat", ".cmd")):
        cmd = ["cmd", "/c"] + cmd
    return run(cmd, timeout=timeout, env=maestro_env())


def maestro_hierarchy(timeout=40):
    cmd = [MAESTRO, "--udid", SERIAL, "hierarchy", "--no-reinstall-driver", "--compact"]
    if os.name == "nt" and MAESTRO.lower().endswith((".bat", ".cmd")):
        cmd = ["cmd", "/c"] + cmd
    return run(cmd, timeout=timeout, env=maestro_env())


# ------------------------------------------------------------------ 断言 / 取证


def load_checks():
    p = FLOWS / "checks.json"
    if p.is_file():
        try:
            return json.loads(p.read_text(encoding="utf-8"))
        except Exception as ex:
            print("[checks] checks.json 解析失败:", ex)
    return {}


def eval_log_checks(name, new_log, crash_new, checks):
    spec = checks.get(name, {})
    require = spec.get("require", [])
    forbid = spec.get("forbid", [])
    fails = []
    for pat in require:
        if not re.search(pat, new_log or "", re.S):
            fails.append("日志缺少必需模式: %s" % pat)
    for pat in forbid:
        m = re.search(pat, new_log or "", re.S)
        if m:
            fails.append("日志命中禁止模式: %s" % pat)
    if spec.get("crash", True) and crash_new.strip():
        fails.append("崩溃文件有新增内容")
    return fails


def new_log_text():
    """自上次运行以来宿主新增日志尾部（最多 20000 字）。"""
    off = RUN_STATE.get("log_size", 0)
    txt = root_tail_from(HOST_LOG, off, limit=20000)
    return txt or ""


def save_evidence(name, attempt, maestro_out, new_log, crash_new):
    EVIDENCE.mkdir(parents=True, exist_ok=True)
    ts = datetime.datetime.now().strftime("%Y%m%d-%H%M%S")
    d = EVIDENCE / ("%s_%s_try%d" % (ts, name, attempt))
    d.mkdir(parents=True, exist_ok=True)
    (d / "maestro.log").write_text(maestro_out or "", encoding="utf-8")
    (d / "host_log_new.txt").write_text(new_log or "", encoding="utf-8")
    if (crash_new or "").strip():
        (d / "crash_new.txt").write_text(crash_new, encoding="utf-8")
    try:
        rc, raw_png = run_bytes([ADB, "-s", SERIAL, "exec-out", "screencap", "-p"], timeout=25)
        if raw_png and raw_png[:8] == b"\x89PNG\r\n\x1a\n":
            (d / "screen.png").write_bytes(raw_png)
        else:
            (d / "screen_fail.txt").write_text(_dec(raw_png or b"")[:500], encoding="utf-8")
    except Exception as ex:
        (d / "screen_fail.txt").write_text(str(ex), encoding="utf-8")
    rc, hier = maestro_hierarchy()
    if hier and hier.startswith("element_num"):
        (d / "hierarchy.csv").write_text(hier, encoding="utf-8")
    return d


def run_bytes(cmd, timeout=30):
    p = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=timeout)
    return p.returncode, p.stdout


def prune_evidence():
    if not EVIDENCE.is_dir():
        return
    cutoff = time.time() - 2 * 86400
    for p in EVIDENCE.iterdir():
        try:
            if p.stat().st_mtime < cutoff:
                shutil.rmtree(p, ignore_errors=True) if p.is_dir() else p.unlink()
        except OSError:
            pass


# ------------------------------------------------------------------ 执行流程


RUN_STATE = {}


def run_flow(name, no_panel=False, retries=1, timeout=DEFAULT_FLOW_TIMEOUT, checks=None):
    flow = Path(name)
    if not flow.is_file():
        cand = FLOWS / (name if name.endswith(".yaml") else name + ".yaml")
        if not cand.is_file():
            print("[run] 找不到 flow:", name)
            return False
        flow = cand
    key = flow.stem
    app_id = flow_app_id(flow)
    checks = checks if checks is not None else load_checks()
    attempts = 1 + max(0, retries)
    for attempt in range(1, attempts + 1):
        print("[run] %s (appId=%s, try %d/%d)" % (flow.name, app_id, attempt, attempts))
        prune_evidence()
        if app_id == HOST_PKG:
            launch_host(open_panel_flag=not no_panel)
        elif app_id == APP_PKG:
            launch_app()
        else:
            time.sleep(0.5)
        RUN_STATE["log_size"] = root_stat(HOST_LOG)
        RUN_STATE["crash_size"] = root_stat(HOST_CRASH)
        t0 = time.time()
        rc, out = run_maestro_test(flow, timeout)
        elapsed = time.time() - t0
        new_log = root_tail_from(HOST_LOG, RUN_STATE["log_size"], limit=20000)
        crash_new = root_tail_from(HOST_CRASH, RUN_STATE["crash_size"], limit=8000)
        log_fails = eval_log_checks(key, new_log, crash_new, checks) if app_id == HOST_PKG else []
        maestro_ok = (rc == 0)
        status = "PASS" if (maestro_ok and not log_fails) else ("TIMEOUT" if rc == 124 else "FAIL")
        print("[run] %s %s (%.1fs, rc=%s)" % (status, flow.stem, elapsed, rc))
        if status == "PASS":
            return True
        tail = "\n".join([l for l in (out or "").splitlines() if l.strip()][-12:])
        print(tail)
        for f in log_fails:
            print("  [!] " + f)
        ev = save_evidence(key, attempt, out, new_log, crash_new)
        print("[evidence] %s" % ev)
        if attempt < attempts:
            # 卡死时 Maestro 驱动可能停在坏状态，清掉重来
            sh("am force-stop %s" % DRIVER_PKG)
            time.sleep(1.5)
    return False


def cmd_check(_args):
    print("== 隐雾 Mist 自动化环境检查 ==")
    print("项目根目录 :", ROOT)
    print("ADB        :", ADB, "| 设备:", SERIAL or "(未连接)")
    print("Maestro    :", MAESTRO, "| JAVA_HOME:", JAVA_HOME or "(未设置)")
    if not SERIAL:
        return 1
    rc, model = sh("getprop ro.product.model")
    rc, rel = sh("getprop ro.build.version.release")
    print("设备型号   : %s (Android %s)" % (model.strip(), rel.strip()))
    print("宿主机版本 : %s (%s)" % (installed_version(HOST_PKG) or "未安装", HOST_PKG))
    print("模块版本   : %s (%s) | 最新产物: %s" % (
        installed_version(APP_PKG) or "未安装", APP_PKG, latest_apk().name if latest_apk() else "无"))
    ok, problems = preflight(auto_fix=False)
    busy = uiautomation_busy()
    print("UiAutomation 占用:", "是" if busy else "否")
    rc, txt = sh("pm list packages")
    pkgs = set(l.replace("package:", "").strip() for l in (txt or "").splitlines())
    print("Maestro helper:", ", ".join("%s=%s" % (p, "OK" if p in pkgs else "缺失") for p in (DRIVER_PKG, SERVER_PKG)))
    if busy:
        print("提示: 先跑一次 run（preflight 会自动清理冲突）")
    if problems:
        print("问题:")
        for p in problems:
            print("  -", p)
    else:
        print("环境: OK")
    return 0 if ok else 1


def cmd_run(args):
    ok, problems = preflight(auto_fix=True)
    if not ok:
        for p in problems:
            print("[preflight] " + p)
        return 2
    if args.build:
        ok, apk = do_build()
        if not ok:
            return 3
    if args.install:
        if not do_install():
            return 4
    checks = load_checks()
    if args.flow == "all":
        flows = sorted(FLOWS.glob("*.yaml"), key=lambda p: p.name)
    else:
        flows = [args.flow]
    results = []
    for f in flows:
        results.append((Path(f).stem, run_flow(f, no_panel=args.no_panel, retries=args.retries, timeout=args.timeout, checks=checks)))
    print("\n== 汇总 ==")
    for name, ok in results:
        print("  %-22s %s" % (name, "PASS" if ok else "FAIL"))
    return 0 if all(ok for _, ok in results) else 1


def _watch_sig():
    items = []
    for base in (MODULE / "src", FLOWS):
        for p in base.rglob("*"):
            if p.is_file():
                st = p.stat()
                items.append((str(p), st.st_mtime_ns, st.st_size))
    for extra in (MODULE / "build.py", Path(__file__).resolve()):
        if extra.is_file():
            st = extra.stat()
            items.append((str(extra), st.st_mtime_ns, st.st_size))
    items.sort()
    return tuple(items)


def cmd_watch(args):
    print("[watch] 监听源码与 flows 改动，改动即 构建→安装→跑 flow（Ctrl+C 退出）")
    last = _watch_sig()
    ok, _ = preflight(auto_fix=True)
    if not ok:
        print("[watch] 环境检查未通过，仍继续监听")
    while True:
        time.sleep(1.5)
        sig = _watch_sig()
        if sig == last:
            continue
        last = sig
        print("\n[watch] 检测到改动", datetime.datetime.now().strftime("%H:%M:%S"))
        ok, apk = do_build()
        if not ok:
            print("[watch] 构建失败，等待下一次改动")
            continue
        if not do_install(apk):
            print("[watch] 安装失败")
            continue
        run_flow(args.flow, no_panel=args.no_panel, retries=args.retries, timeout=args.timeout)


def cmd_logs(args):
    size = root_stat(HOST_LOG)
    start = max(0, size - args.n * 120)
    txt = root_tail_from(HOST_LOG, start, limit=args.n * 300)
    print("== 宿主运行日志（末 %s 行，共 %s 字节）==" % (args.n, size))
    lines = (txt or "").splitlines()
    print("\n".join(lines[-args.n:]))
    csize = root_stat(HOST_CRASH)
    if csize:
        print("\n== 崩溃日志（%s 字节）==" % csize)
        print(root_tail_from(HOST_CRASH, max(0, csize - 2000), limit=3000))
    return 0


def main():
    ap = argparse.ArgumentParser(description="隐雾 Mist 真机自动化编排")
    sub = ap.add_subparsers(dest="cmd")

    sub.add_parser("check", help="检查 adb / Maestro / helper / 冲突占用")

    r = sub.add_parser("run", help="跑一个 flow（或 all）")
    r.add_argument("flow")
    r.add_argument("--build", action="store_true", help="先构建")
    r.add_argument("--install", action="store_true", help="安装最新产物")
    r.add_argument("--no-panel", action="store_true", help="宿主 flow 不自动长按唤出面板")
    r.add_argument("--retries", type=int, default=1, help="失败重试次数（默认 1）")
    r.add_argument("--timeout", type=int, default=DEFAULT_FLOW_TIMEOUT, help="单次 flow 超时秒数")

    w = sub.add_parser("watch", help="监听源码改动并循环 构建→安装→跑 flow")
    w.add_argument("flow")
    w.add_argument("--no-panel", action="store_true")
    w.add_argument("--retries", type=int, default=1)
    w.add_argument("--timeout", type=int, default=DEFAULT_FLOW_TIMEOUT)

    lg = sub.add_parser("logs", help="看宿主运行日志与崩溃日志尾部")
    lg.add_argument("-n", type=int, default=40)

    args = ap.parse_args()
    if args.cmd == "check":
        return cmd_check(args)
    if args.cmd == "run":
        return cmd_run(args)
    if args.cmd == "watch":
        return cmd_watch(args)
    if args.cmd == "logs":
        return cmd_logs(args)
    ap.print_help()
    return 0


if __name__ == "__main__":
    sys.exit(main())
