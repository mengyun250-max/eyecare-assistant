#!/usr/bin/env python3
"""在已做好的 APK 上改：复用它的资源与清单，只替换被修改的代码与清单字段。

  python3 build_orig.py
"""
import os, shutil, struct, subprocess, sys, zipfile, zlib
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "tools"))
from axml import Axml, ANDROID
import axmldec
import a11yxml

ROOT = os.path.dirname(os.path.abspath(__file__))
T = lambda *p: os.path.join(ROOT, *p)
# 以下都在 main() 里按命令行参数覆盖
BASE_APK = T("base", "base.apk")     # 要改造的原始 APK
SRC = T("src", "sources")            # 反编译出来的 java 源码目录
KEYSTORE = T("keys", "app.jks")      # 你的私签
KS_PASS, KEY_PASS, ALIAS = "", "", "app"
OUT_NAME = "app-custom.apk"
VERSION_CODE = 1
VERSION_NAME = "1.0"
NEW_PACKAGE = None   # 改包名（并存测试包用）
NEW_LABEL = None     # 应用名改成字面量（并存时好区分）
# 桌面小组件：(receiver 类名, appwidget-provider 资源 id, 选择器里显示的标签)
WIDGETS = [
    (".EyecareWidget", 0x7f040001, "护眼助手"),
    (".RhythmWidget", 0x7f040002, "护眼节奏"),
    (".BackgroundWidget", 0x7f040003, "护眼背景"),
]

EXPORTED_RES = 0x01010010
LABEL_RES = 0x01010001
NAME_RES = 0x01010003
CONFIG_CHANGES_RES = 0x0101001F
FOREGROUND_SERVICE_TYPE_RES = 0x01010599
FGS_MEDIA_PROJECTION = 0x00000020
# orientation|screenSize|smallestScreenSize|screenLayout|keyboardHidden|navigation|density
# 不含 uiMode：深色模式切换仍要重建 Activity，否则系统控件的主题颜色不会更新
# 0x0200 = uiMode：不加的话系统切深色模式会重建 Activity，排版弹窗被直接关掉
CONFIG_FLAGS = 0x0080 | 0x0400 | 0x0800 | 0x0100 | 0x0020 | 0x0040 | 0x1000 | 0x0200
# 不能删 QUERY_ALL_PACKAGES：targetSdk 35 有包可见性限制，没有它
# getApplicationInfo() 取别的应用会抛 NameNotFoundException，
# 应用列表/历史记录就只能回落到显示包名。
DROP_PERMISSIONS = set()
# 原包没有网络权限：字体下载/任何 HTTP 请求都会被系统直接拒绝（EACCES），
# 表现就是「下载一直失败」。这里按需补上。
# Shizuku SDK（rikka.shizuku api/provider 13.1.5，从 aar 里解出的 classes.jar）
SZ_JARS = [T("libs", "api.jar"), T("libs", "provider.jar"), T("libs", "aidl.jar")]
# aidl.jar 提供 moe.shizuku.server.* 的 AIDL stub：ShizukuProvider.handleSendBinder()
# 会 new IShizukuApplication.Stub()，缺了就在 binder 线程抛 NoClassDefFoundError。
SZ_PERM = "moe.shizuku.manager.permission.API_V23"


ADD_PERMISSIONS = [
    "com.android.permission.GET_INSTALLED_APPS",
    # 精确闹钟：Android 14+ 对新装且 target 33+ 的应用默认拒绝 SCHEDULE_EXACT_ALARM，
    # 提醒类应用声明 USE_EXACT_ALARM 才会在安装时直接授予，否则进程被杀后闹钟降级成非精确，
    # 而非精确闹钟广播不能后台拉起前台服务（ForegroundServiceStartNotAllowedException）。
    "android.permission.USE_EXACT_ALARM",
    # Shizuku：声明后才能被 Shizuku 授权（同 DSH Go）
    SZ_PERM,
    # 可选 Shizuku 增强：下载完成后用系统安装器安装；只在用户主动安装时请求
    "android.permission.REQUEST_INSTALL_PACKAGES",
    # 可选 Shizuku 下载：DownloadManager 写入系统下载目录需要联网权限
    "android.permission.INTERNET",
]
if os.environ.get("EC_MEDIA_PROJECTION"):
    # A 路（MediaProjection + AudioPlaybackCapture 按 UID 取证）需要；默认不开
    ADD_PERMISSIONS += [
        "android.permission.RECORD_AUDIO",
        "android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION",
    ]


def write_zip_aligned(entries, path, align_names=("resources.arsc",)):
    """最小 zip 写入器：指定条目按 4 字节对齐，STORED 条目不再压缩。"""
    NAMES_ALIGN = set(align_names)
    central = []
    with open(path, "wb") as f:
        for name, data, stored in entries:
            nameb = name.encode("utf-8")
            pad = 0
            if name in NAMES_ALIGN:
                pad = (4 - ((f.tell() + 30 + len(nameb)) % 4)) % 4
            extra = struct.pack("<HH", 0xD935, pad - 4) + b"\x00" * (pad - 4) if pad >= 4 else b""
            if name in NAMES_ALIGN and pad and pad < 4:
                # 用空 header 补齐：id 0 长度 0 的连续块（长度必须是偶数）
                extra = struct.pack("<HH", 0, 0) * (pad // 4) + b"\x00" * (pad % 4)
            if stored:
                payload = data
            else:
                co = zlib.compressobj(9, zlib.DEFLATED, -15)  # raw deflate，ZIP 要求
                payload = co.compress(data) + co.flush()
            method = 0 if stored else 8
            crc = zlib.crc32(data) & 0xFFFFFFFF
            off = f.tell()
            f.write(struct.pack("<IHHHHHIIIHH", 0x04034B50, 20, 0, method, 0, 0,
                                crc, len(payload), len(data), len(nameb), len(extra)))
            f.write(nameb)
            f.write(extra)
            data_off = f.tell()
            f.write(payload)
            central.append((nameb, method, crc, len(payload), len(data), off, len(extra), data_off))
        cd_start = f.tell()
        for nameb, method, crc, csize, usize, off, elen, _ in central:
            f.write(struct.pack("<IHHHHHHIIIHHHHHII", 0x02014B50, 20, 20, 0, method, 0, 0,
                                crc, csize, usize, len(nameb), elen, 0, 0, 0, 0, off))
            f.write(nameb)
            f.write(b"\x00" * elen)
        cd_size = f.tell() - cd_start
        f.write(struct.pack("<IHHHHIIH", 0x06054B50, 0, 0, len(central), len(central),
                            cd_size, cd_start, 0))
    return central


def run(cmd, **kw):
    p = subprocess.run(cmd, capture_output=True, text=True, **kw)
    if p.returncode != 0:
        print("FAILED:", " ".join(cmd)); print(p.stdout[-3000:]); print(p.stderr[-3000:]); sys.exit(1)
    return p


def build_resources(outdir):
    """用 aapt2 从 res/ 重建资源表（保留原有资源 ID）；没有 res/ 时返回 None。"""
    resdir = T("res")
    ids_file = T("res_ids.txt")
    if not os.path.isdir(resdir) or not os.path.exists(ids_file):
        return None
    aapt2 = None
    for cand in ("/opt/android/bin/aapt2", shutil.which("aapt2")):
        if cand and os.path.exists(cand) and os.access(cand, os.X_OK):
            aapt2 = cand
            break
    if aapt2 is None:
        print("找不到可用的 aapt2"); sys.exit(1)
    jar = None
    for cand in ("/opt/android/platforms/android-36/android.jar",
                 "/opt/android/platforms/android-35/android.jar",
                 T("tools", "android.jar")):
        if os.path.exists(cand):
            jar = cand
            break
    if jar is None:
        print("找不到 android.jar"); sys.exit(1)
    tmp = os.path.join(outdir, "resbuild")
    os.makedirs(tmp, exist_ok=True)
    compiled = os.path.join(tmp, "compiled.zip")
    linked = os.path.join(tmp, "resources.apk")
    manifest = os.path.join(tmp, "manifest.xml")
    for p in (compiled, linked):
        if os.path.exists(p):
            os.remove(p)
    pkg = NEW_PACKAGE or "com.eyecare.app"
    with open(manifest, "w", encoding="utf-8") as f:
        f.write('<?xml version="1.0" encoding="utf-8"?>\n'
                '<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="%s" />\n' % pkg)
    ids_src = ids_file
    if pkg != "com.eyecare.app":
        ids_tmp = os.path.join(tmp, "res_ids.txt")
        with open(ids_file, "r", encoding="utf-8") as f:
            text = f.read()
        with open(ids_tmp, "w", encoding="utf-8") as f:
            f.write(text.replace("com.eyecare.app:", pkg + ":"))
        ids_src = ids_tmp
    run([aapt2, "compile", "--dir", resdir, "-o", compiled])
    run([aapt2, "link", "-o", linked, "-I", jar, "--manifest", manifest,
         "--stable-ids", ids_src, "--min-sdk-version", "26", "--target-sdk-version", "35",
         "--version-code", str(VERSION_CODE), "--version-name", VERSION_NAME, compiled])
    dump = run([aapt2, "dump", "resources", linked])
    for _, info_id, label in WIDGETS:
        if ("resource 0x%08x" % info_id) not in dump.stdout:
            print("资源构建异常：缺少小组件配置资源 " + label); sys.exit(1)
    print("aapt2 ok ->", linked)
    return linked


def patch_manifest(data):
    strings, resmap, root = axmldec.parse(data)
    changed = {"receivers": [], "dropped": []}

    if NEW_PACKAGE:
        strings.append(NEW_PACKAGE)
        for a in root[0]["attrs"]:
            if a["rawname"] == "package":
                a["dtype"] = 0x03
                a["value"] = len(strings) - 1
                a["raw"] = None
                break
        changed["package"] = NEW_PACKAGE

    if NEW_LABEL:
        strings.append(NEW_LABEL)
        for app in root[0]["children"]:
            if app["tag"] != "application":
                continue
            for a in app["attrs"]:
                if a["rawname"] == "label":
                    a["dtype"] = 0x03
                    a["value"] = len(strings) - 1
                    a["raw"] = None
                    break
        changed["label"] = NEW_LABEL

    def put_str(el, resid, val):
        for a in el["attrs"]:
            if a["resid"] == resid:
                strings.append(val)
                a["dtype"] = 0x03
                a["value"] = len(strings) - 1
                a["raw"] = None
                return True
        return False

    def put_int(el, resid, val):
        for a in el["attrs"]:
            if a["resid"] == resid:
                a["dtype"] = 0x10
                a["value"] = val
                a["raw"] = None
                return True
        return False

    def walk(el, parent=None):
        if el["tag"] == "uses-permission":
            nm = None
            for a in el["attrs"]:
                if a["resid"] == 0x01010003 and a["dtype"] == 0x03:
                    nm = strings[a["value"]]
            if nm in DROP_PERMISSIONS:
                changed["dropped"].append(nm)
                return None
        if el["tag"] == "activity":
            # 让 MainActivity 自己处理旋转/分屏/深色切换，避免系统整页重建（闪白 + 两遍全量刷新）
            nm = None
            for a in el["attrs"]:
                if a["resid"] == NAME_RES and a["dtype"] == 0x03:
                    nm = strings[a["value"]]
            if nm == ".MainActivity":
                if not any(a["resid"] == CONFIG_CHANGES_RES for a in el["attrs"]):
                    strings.append("configChanges")
                    cname = len(strings) - 1
                    # 资源映射表要和字符串池对齐：没有 resid，PackageParser 认不出这个属性
                    while len(resmap) <= cname:
                        resmap.append(0)
                    resmap[cname] = CONFIG_CHANGES_RES
                    ns_idx = strings.index("http://schemas.android.com/apk/res/android")
                    el["attrs"].append({
                        "ns": ns_idx, "name": cname, "rawname": "configChanges",
                        "resid": CONFIG_CHANGES_RES, "raw": None,
                        "dtype": 0x11, "value": CONFIG_FLAGS,
                    })
                    changed.setdefault("configChanges", []).append(".MainActivity")
        if el["tag"] == "service":
            nm = None
            for a in el["attrs"]:
                if a["resid"] == NAME_RES and a["dtype"] == 0x03:
                    nm = strings[a["value"]]
            if nm == ".ReminderService":
                for a in el["attrs"]:
                    if a["resid"] == FOREGROUND_SERVICE_TYPE_RES:
                        # 保留原有的 specialUse(0x40000000)，补上 mediaProjection
                        a["dtype"] = 0x11
                        if os.environ.get("EC_MEDIA_PROJECTION"):
                            a["value"] = a["value"] | FGS_MEDIA_PROJECTION
                        a["raw"] = None
                        changed.setdefault("fgsType", []).append(hex(a["value"]))
        if el["tag"] == "receiver":
            found = False
            for a in el["attrs"]:
                if a["resid"] == EXPORTED_RES:
                    a["dtype"] = 0x12
                    a["value"] = 0
                    a["raw"] = None
                    found = True
            if found:
                nm = ""
                for a in el["attrs"]:
                    if a["resid"] == 0x01010003 and a["dtype"] == 0x03:
                        nm = strings[a["value"]]
                changed["receivers"].append(nm)
        kids = []
        for c in el["children"]:
            r = walk(c, el)
            if r is not None:
                kids.append(r)
        el["children"] = kids
        return el

    # 注入全屏用眼数据页：克隆 MainActivity 的 activity 声明，去掉 intent-filter，导出 false。
    for e in root:
        if e["tag"] != "manifest":
            continue
        for app in e["children"]:
            if app["tag"] != "application":
                continue
            for inject in (".UsageActivity",):
                names = []
                for c in app["children"]:
                    if c["tag"] != "activity":
                        continue
                    for a in c["attrs"]:
                        if a["resid"] == NAME_RES and a["dtype"] == 0x03:
                            names.append(strings[a["value"]])
                if any(n.endswith(inject) or n == inject for n in names):
                    continue
                tpl = None
                for c in app["children"]:
                    if c["tag"] != "activity":
                        continue
                    nm = None
                    for a in c["attrs"]:
                        if a["resid"] == NAME_RES and a["dtype"] == 0x03:
                            nm = strings[a["value"]]
                    if nm is not None and nm.endswith("MainActivity"):
                        tpl = c
                        break
                if tpl is None:
                    continue
                import copy as _copy
                act = _copy.deepcopy(tpl)
                act["children"] = []
                strings.append(inject)
                nidx = len(strings) - 1
                for a in act["attrs"]:
                    if a["resid"] == NAME_RES:
                        a["dtype"] = 0x03
                        a["value"] = nidx
                        a["raw"] = None
                    elif a["resid"] == EXPORTED_RES:
                        a["dtype"] = 0x12
                        a["value"] = 0
                        a["raw"] = None
                app["children"].append(act)
                changed.setdefault("activities", []).append(inject)

    root = [walk(e) for e in root if e is not None]

    # 注入桌面小组件接收器。注意 walk() 会把普通 receiver 强制 exported=false，
    # 所以这里放在 walk 之后，并显式声明 exported=true（与 NextTodo 的组件一致）。
    for e in root:
        if e["tag"] != "manifest":
            continue
        for app in e["children"]:
            if app["tag"] != "application":
                continue
            existing = set()
            for c in app["children"]:
                if c["tag"] != "receiver":
                    continue
                for a in c["attrs"]:
                    if (a["resid"] == NAME_RES and a["dtype"] == 0x03
                            and 0 <= a["value"] < len(strings)):
                        existing.add(strings[a["value"]])
            ns_idx = strings.index("http://schemas.android.com/apk/res/android")

            def mk_widget_attr(resid, name, str_val=None, int_val=None,
                               dtype=0x03, ref_val=None):
                if name in strings:
                    ni = strings.index(name)
                else:
                    strings.append(name)
                    ni = len(strings) - 1
                while len(resmap) <= ni:
                    resmap.append(0)
                resmap[ni] = resid
                if str_val is not None:
                    strings.append(str_val)
                    vi = len(strings) - 1
                elif ref_val is not None:
                    vi = ref_val
                else:
                    vi = int_val
                return dict(ns=ns_idx, name=ni, rawname=name, resid=resid,
                            raw=None, dtype=dtype, value=vi)

            for receiver, info_id, label in WIDGETS:
                if receiver in existing:
                    continue
                rec = dict(tag="receiver", ns=0xFFFFFFFF, attrs=[
                    mk_widget_attr(NAME_RES, "name", str_val=receiver),
                    mk_widget_attr(EXPORTED_RES, "exported", int_val=0xFFFFFFFF, dtype=0x12),
                    mk_widget_attr(LABEL_RES, "label", str_val=label),
                ], children=[
                    dict(tag="intent-filter", ns=0xFFFFFFFF, attrs=[], children=[
                        dict(tag="action", ns=0xFFFFFFFF, children=[], attrs=[
                            mk_widget_attr(NAME_RES, "name",
                                           str_val="android.appwidget.action.APPWIDGET_UPDATE"),
                        ]),
                    ]),
                    dict(tag="meta-data", ns=0xFFFFFFFF, attrs=[
                        mk_widget_attr(NAME_RES, "name", str_val="android.appwidget.provider"),
                        mk_widget_attr(0x01010025, "resource", ref_val=info_id, dtype=0x01),
                    ], children=[]),
                ])
                rec["attrs"].sort(key=lambda a: a["resid"])
                app["children"].append(rec)
                changed.setdefault("widget", []).append(receiver)

    for e in root:
        if e["tag"] == "manifest":
            put_int(e, 0x0101021b, VERSION_CODE)
            put_str(e, 0x0101021c, VERSION_NAME)
            changed["version"] = VERSION_NAME + " (" + str(VERSION_CODE) + ")"
            added = []
            # 模板：拿第一条已有的 uses-permission 的属性结构，保证命名空间/属性索引和原包一致
            tpl = None
            have = set()
            for c in e["children"]:
                if c["tag"] != "uses-permission":
                    continue
                for a in c["attrs"]:
                    if a["resid"] == 0x01010003 and a["dtype"] == 0x03:
                        have.add(strings[a["value"]])
                if tpl is None:
                    tpl = c
            if tpl is not None:
                pos = 0
                for i, c in enumerate(e["children"]):
                    if c["tag"] == "uses-permission":
                        pos = i + 1
                for perm in ADD_PERMISSIONS:
                    if perm in have:
                        continue
                    strings.append(perm)
                    nidx = len(strings) - 1
                    na = None
                    for a in tpl["attrs"]:
                        if a["resid"] == 0x01010003:
                            na = a
                            break
                    if na is None:
                        continue
                    e["children"].insert(pos, dict(
                        tag="uses-permission", ns=tpl["ns"], children=[],
                        attrs=[dict(ns=na["ns"], name=na["name"], rawname="name",
                                    resid=0x01010003, raw=None, dtype=0x03, value=nidx)]))
                    pos += 1
                    added.append(perm)
                # 注入 <queries><intent><action MAIN/><category LAUNCHER/></intent></queries>
                # 在 OPPO (ColorOS) / MIUI 等将 QUERY_ALL_PACKAGES 管制成默认拒绝隐私权限的 ROM 上，
                # 有了 <queries> 显式声明，queryIntentActivities / getInstalledApplications 仍能看到所有桌面应用
                # 注入 Shizuku 的 ContentProvider（与 DSH Go 的声明一致）：
                # 客户端要先有 rikka.shizuku.ShizukuProvider，Shizuku 才能把服务 binder 交给本应用。
                for app in e["children"]:
                    if app["tag"] != "application":
                        continue
                    has = False
                    for c in app["children"]:
                        if c["tag"] != "provider":
                            continue
                        for a in c["attrs"]:
                            if a["dtype"] == 0x03 and strings[a["value"]].endswith("ShizukuProvider"):
                                has = True
                    if has:
                        continue
                    ns_idx = strings.index("http://schemas.android.com/apk/res/android")

                    def mk(resid, name, str_val=None, int_val=None, dtype=0x03):
                        if name in strings:
                            ni = strings.index(name)
                        else:
                            strings.append(name)
                            ni = len(strings) - 1
                        while len(resmap) <= ni:
                            resmap.append(0)
                        resmap[ni] = resid
                        if str_val is not None:
                            strings.append(str_val)
                            vi = len(strings) - 1
                        else:
                            vi = int_val
                        return dict(ns=ns_idx, name=ni, rawname=name, resid=resid,
                                    raw=None, dtype=dtype, value=vi)

                    pkg_name = NEW_PACKAGE or "com.eyecare.app"
                    prov = dict(tag="provider", ns=0xFFFFFFFF, children=[], attrs=[
                        mk(NAME_RES, "name", str_val="rikka.shizuku.ShizukuProvider"),
                        mk(0x01010018, "authorities", str_val=pkg_name + ".shizuku"),
                        mk(0x01010010, "exported", int_val=0xFFFFFFFF, dtype=0x12),
                        mk(0x0101000e, "enabled", int_val=0xFFFFFFFF, dtype=0x12),
                        mk(0x01010013, "multiprocess", int_val=0, dtype=0x12),
                        mk(0x01010006, "permission",
                           str_val="android.permission.INTERACT_ACROSS_USERS_FULL"),
                    ])
                    # aapt 会把属性按资源 ID 升序排列；AssetManager.applyStyle 用二分查找
                    # 命中 styleable，乱序会让 android:exported 读不到（默认 false），
                    # ShizukuProvider.attachInfo 会直接抛 "android:exported must be true"。
                    prov["attrs"].sort(key=lambda a: a["resid"])
                    app["children"].append(prov)
                    added.append("<provider:ShizukuProvider>")
                if not any(c["tag"] == "queries" for c in e["children"]):  
                    na = None
                    for a in tpl["attrs"]:
                        if a["resid"] == 0x01010003:
                            na = a
                            break
                    if na is not None:
                        def s_idx(val):
                            if val in strings:
                                return strings.index(val)
                            strings.append(val)
                            return len(strings) - 1
                        act_idx = s_idx("android.intent.action.MAIN")
                        cat_idx = s_idx("android.intent.category.LAUNCHER")
                        q_node = dict(
                            tag="queries", ns=0xFFFFFFFF, attrs=[],
                            children=[dict(
                                tag="intent", ns=0xFFFFFFFF, attrs=[],
                                children=[
                                    dict(tag="action", ns=0xFFFFFFFF, children=[],
                                         attrs=[dict(ns=na["ns"], name=na["name"], rawname="name",
                                                     resid=0x01010003, raw=None, dtype=0x03, value=act_idx)]),
                                    dict(tag="category", ns=0xFFFFFFFF, children=[],
                                         attrs=[dict(ns=na["ns"], name=na["name"], rawname="name",
                                                     resid=0x01010003, raw=None, dtype=0x03, value=cat_idx)]),
                                ]
                            )]
                        )
                        e["children"].insert(pos, q_node)
                        added.append("<queries:MAIN/LAUNCHER>")
            changed["added"] = added

    out = Axml()
    out.seed(strings, resmap)

    def emit(el):
        attrs = []
        for a in el["attrs"]:
            ns = None if a["ns"] == 0xFFFFFFFF else strings[a["ns"]]
            name = strings[a["name"]]
            dt = a["dtype"]
            if dt == 0x03:
                attrs.append((ns, name, "s", strings[a["value"]]))
            elif dt == 0x12:
                attrs.append((ns, name, "b", a["value"] != 0))
            elif dt == 0x01:
                attrs.append((ns, name, "r", a["value"]))
            elif dt in (0x10, 0x11):
                attrs.append((ns, name, "i", a["value"]))
            else:
                continue
        out.start(el["tag"], attrs, ns=ANDROID if el["ns"] != 0xFFFFFFFF else None)
        for c in el["children"]:
            emit(c)
        out.end(el["tag"])

    for e in root:
        emit(e)
    # 顶层已经带过一次命名空间，避免重复
    if out._ns_done:
        out._ns_done = False
    return out.bytes(), changed


def parse_args(argv):
    import argparse
    ap = argparse.ArgumentParser(
        prog="build_orig.py",
        description="在已有 APK 上改代码/清单，复用它的资源，重新签名出包（不需要 aapt2）")
    ap.add_argument("--base", required=True, help="原始 APK 路径（资源和清单来源）")
    ap.add_argument("--src", required=True, help="java 源码目录（含包路径）")
    ap.add_argument("--ks", required=True, help="签名 keystore 路径（.jks/.keystore）")
    ap.add_argument("--alias", default=None, help="key alias，省略则取 keystore 里第一个")
    ap.add_argument("--ks-pass", default="", help="keystore 密码")
    ap.add_argument("--key-pass", default=None, help="key 密码，省略则同 keystore 密码")
    ap.add_argument("--version-name", default=None, help="覆盖 versionName")
    ap.add_argument("--version-code", type=int, default=None, help="覆盖 versionCode")
    ap.add_argument("--out", default=None, help="输出文件名")
    ap.add_argument("--out-dir", default="dist", help="输出目录（默认 dist/）")
    ap.add_argument("--package", default=None, help="改清单 package（换包名与现有应用并存；源码包名要同步改）")
    ap.add_argument("--label", default=None, help="把 application 的 label 改成这个字面量")
    ap.add_argument("--copy-to", default="/sdcard/Download/DSH-Go", help="额外复制到手机目录，传空串跳过")
    return ap.parse_args(argv)


def first_alias(ks, store_pass):
    p = run(["keytool", "-list", "-keystore", ks, "-storepass", store_pass])
    for line in p.stdout.splitlines():
        if "PrivateKeyEntry" in line or ",PrivateKeyEntry" in line:
            return line.split(",")[0].strip()
    return None


def main():
    global BASE_APK, SRC, KEYSTORE, KS_PASS, KEY_PASS, ALIAS, OUT_NAME, VERSION_CODE, VERSION_NAME, NEW_PACKAGE, NEW_LABEL
    a = parse_args(sys.argv[1:])
    BASE_APK = os.path.abspath(a.base)
    SRC = os.path.abspath(a.src)
    KEYSTORE = os.path.abspath(a.ks)
    KS_PASS = a.ks_pass
    KEY_PASS = a.key_pass if a.key_pass is not None else a.ks_pass
    ALIAS = a.alias or first_alias(KEYSTORE, KS_PASS)
    if not ALIAS:
        print("keystore 里找不到私钥条目，用 --alias 指定"); sys.exit(1)
    if a.version_name: VERSION_NAME = a.version_name
    if a.version_code is not None: VERSION_CODE = a.version_code
    NEW_PACKAGE = a.package
    NEW_LABEL = a.label
    OUT_NAME = a.out or ("%s-%s.apk" % (os.path.splitext(os.path.basename(BASE_APK))[0], VERSION_NAME))
    for label, path in (("base apk", BASE_APK), ("源码目录", SRC), ("keystore", KEYSTORE)):
        if not os.path.exists(path):
            print("找不到 %s: %s" % (label, path)); sys.exit(1)

    out = T(a.out_dir)
    shutil.rmtree(out, ignore_errors=True)
    os.makedirs(os.path.join(out, "classes"), exist_ok=True)
    os.makedirs(os.path.join(out, "dex"), exist_ok=True)
    OUTD = out

    res_apk = build_resources(OUTD)

    # 无障碍配置与运行期能力来自同一组常量：先改配置、再生成常量、最后编译。
    base_zip = zipfile.ZipFile(BASE_APK)
    base_svc_xml = base_zip.read("res/xml/accessibility_service_config.xml")
    a11y_mode = os.environ.get("EC_A11Y_MODE", "full").strip().lower()
    if a11y_mode == "minimal":
        svc_xml = base_svc_xml
        exp_types, exp_flags, exp_timeout, exp_canret = 0x400020, 0x1, 100, 0
        cfg_id = "minimal"
        print("a11y config: minimal (base xml unchanged)")
    else:
        svc_xml, old_ev = a11yxml.set_flag(base_svc_xml, "accessibilityEventTypes", 0x401023)
        svc_xml, old_to = a11yxml.set_flag(svc_xml, "notificationTimeout", 0)
        svc_xml, old_cr = a11yxml.set_flag(svc_xml, "canRetrieveWindowContent", 1)
        svc_xml, old_fl = a11yxml.set_flag(svc_xml, "accessibilityFlags", 0x43)
        exp_types, exp_flags, exp_timeout, exp_canret = 0x401023, 0x43, 0, 1
        want_gesture = os.environ.get("EC_A11Y_GESTURE", "1").strip() == "1"
        if want_gesture:
            svc_xml = a11yxml.add_gesture(svc_xml)
        exp_gesture = 1 if want_gesture else 0
        cfg_id = "full-gesture" if want_gesture else "full-1"
        print("a11y config: eventTypes 0x%x -> 0x%x, timeout %d -> 0, canRetrieve %d -> 1, flags 0x%x -> 0x43, canPerformGestures=%s"
              % (old_ev, exp_types, old_to, old_cr, old_fl, want_gesture))
    _strs, _ress, _root = axmldec.parse(svc_xml)
    _attrs = {a["rawname"]: a["value"] for a in _root[0]["attrs"]}
    if (_attrs.get("accessibilityEventTypes") != exp_types
            or _attrs.get("notificationTimeout") != exp_timeout
            or int(_attrs.get("canRetrieveWindowContent") or 0) != exp_canret
            or _attrs.get("accessibilityFlags") != exp_flags
            or int(_attrs.get("canPerformGestures") or 0) != exp_gesture):
        print("a11y config mismatch:", _attrs)
        sys.exit(1)
    gen_dir = T("build", "gen", "com", "eyecare", "app")
    os.makedirs(gen_dir, exist_ok=True)
    gen_file = os.path.join(gen_dir, "GenA11yCaps.java")
    with open(gen_file, "w", encoding="utf-8") as f:
        f.write("package com.eyecare.app;\n\n"
                "final class GenA11yCaps {\n"
                "    static final int EVENT_TYPES = 0x%X;\n"
                "    static final int FLAGS = 0x%X;\n"
                "    static final int NOTIFICATION_TIMEOUT = %d;\n"
                "    static final boolean CAN_RETRIEVE = %s;\n"
                "    static final String CONFIG_ID = \"%s\";\n"
                "}\n" % (exp_types, exp_flags, exp_timeout,
                         "true" if exp_canret else "false", cfg_id))

    srcs = [gen_file]
    for base, _, files in os.walk(SRC):
        srcs += [os.path.join(base, f) for f in files if f.endswith(".java")]
    run(["javac", "-source", "8", "-target", "8", "-nowarn", "-encoding", "UTF-8",
         "-classpath", os.pathsep.join([T("tools", "android.jar")] + SZ_JARS),
         "-d", os.path.join(OUTD, "classes")] + srcs)
    classes = []
    for base, _, files in os.walk(os.path.join(OUTD, "classes")):
        classes += [os.path.join(base, f) for f in files if f.endswith(".class")]
    # d8 用 build-tools 36 里那份：tools/d8.jar 是 R8 8.2.2-dev，处理较新的 javac 输出
    # 会抛 NPE（String.length() on null），新版没这个问题
    d8jar = "/opt/android/build-tools/36.0.0/lib/d8.jar"
    if not os.path.exists(d8jar):
        d8jar = T("tools", "d8.jar")
    run(["java", "-cp", d8jar, "com.android.tools.r8.D8", "--release",
         "--min-api", "26", "--lib", T("tools", "android.jar"),
         "--output", os.path.join(OUTD, "dex")] + classes + SZ_JARS)
    dex = open(os.path.join(OUTD, "dex", "classes.dex"), "rb").read()
    print(f"javac+d8 ok ({len(srcs)} files) -> dex {len(dex)}")

    src = base_zip
    mf, ch = patch_manifest(src.read("AndroidManifest.xml"))
    print("manifest patched:", ch, "->", len(mf), "bytes")

    unsigned = os.path.join(OUTD, "unsigned.apk")
    entries = [("AndroidManifest.xml", mf, False), ("classes.dex", dex, False)]
    kept = []
    # 新的应用图标（矢量 XML）：tools/mkicon.py 生成，存在就替换基础包里的同路径条目
    icon_path = T("build", "ic_app.xml")
    icon_new = open(icon_path, "rb").read() if os.path.exists(icon_path) else None
    if res_apk is not None:
        res_zip = zipfile.ZipFile(res_apk)
        res_names = set()
        for i in res_zip.infolist():
            n = i.filename
            res_names.add(n)
            if n in ("AndroidManifest.xml", "classes.dex") or n.startswith("META-INF/"):
                continue
            data = res_zip.read(n)
            if n == "res/xml/accessibility_service_config.xml":
                entries.append((n, svc_xml, False))
                kept.append(n + " (a11y " + cfg_id + ")")
                continue
            if n == "res/drawable/ic_app.xml" and icon_new is not None:
                entries.append((n, icon_new, False))
                kept.append(n + " (replaced)")
                continue
            entries.append((n, data, n == "resources.arsc"))
            kept.append(n)
        # 保留基础包里不在重建资源表中的条目（正常只有 android manifest/dex）
        for i in src.infolist():
            n = i.filename
            if (n in res_names or n in ("AndroidManifest.xml", "classes.dex")
                    or n.startswith("META-INF/")):
                continue
            entries.append((n, src.read(n), n == "resources.arsc"))
            kept.append(n + " (base)")
    else:
        for i in src.infolist():
            n = i.filename
            if n in ("AndroidManifest.xml", "classes.dex") or n.startswith("META-INF/"):
                continue
            data = src.read(n)
            if n == "res/xml/accessibility_service_config.xml":
                entries.append((n, svc_xml, False))
                kept.append(n + " (a11y " + cfg_id + ")")
                continue
            if n == "res/drawable/ic_app.xml" and icon_new is not None:
                data = icon_new
                kept.append(n + " (replaced)")
                entries.append((n, data, False))
                continue
            entries.append((n, data, n == "resources.arsc"))
            kept.append(n)
    write_zip_aligned(entries, unsigned)
    print("kept resources:", kept)

    final = T(out, OUT_NAME)
    run(["java", "-jar", T("tools", "apksigner.jar"), "sign", "--ks", KEYSTORE,
         "--ks-key-alias", ALIAS,
         "--ks-pass", "pass:" + KS_PASS, "--key-pass", "pass:" + KEY_PASS,
         "--min-sdk-version", "26",
         "--v1-signing-enabled", "true", "--v2-signing-enabled", "true",
         "--v3-signing-enabled", "true", "--out", final, unsigned])
    # min-sdk 23 时 apksigner 才会校验 v1；24+ 只校验 v2/v3，v1 会显示 false
    v = run(["java", "-jar", T("tools", "apksigner.jar"), "verify", "--min-sdk-version", "23",
             "--verbose", final])
    print(v.stdout.strip().splitlines()[:4])
    if a.copy_to:
        os.makedirs(a.copy_to, exist_ok=True)
        shutil.copy(final, a.copy_to)
        print("已复制到", a.copy_to)
    print("APK:", final, os.path.getsize(final))
    backup_release(final)


def backup_release(apk):
    """构建成功后把产物归档到 backup/：版本号统一命名 + index.tsv 记账。

    放在构建成功之后（而不是 rmtree 之前）更稳：每次成功构建都留一份，
    dist 被清掉也不影响；失败就跳过，绝不打断构建。
    """
    try:
        import hashlib, time
        bak = os.path.join(os.path.dirname(os.path.abspath(__file__)), "backup")
        os.makedirs(bak, exist_ok=True)
        stamp = time.strftime("%Y%m%d_%H%M")
        dst = os.path.join(bak, "eye_care_usage_%03d_%s.apk" % (VERSION_CODE, stamp))
        if not os.path.exists(dst):
            shutil.copy2(apk, dst)
        h = hashlib.sha256(open(dst, "rb").read()).hexdigest()[:12]
        index = os.path.join(bak, "index.tsv")
        line = "\t".join([str(VERSION_CODE), str(VERSION_NAME), stamp,
                          str(os.path.getsize(dst)), h, os.path.basename(dst)])
        head = ""
        if os.path.exists(index):
            head = open(index, "r", encoding="utf-8").read()
        if line not in head:
            with open(index, "a", encoding="utf-8") as f:
                if not head:
                    f.write("code\tversionName\tbuilt\tbytes\tsha256_12\tfile\n")
                f.write(line + "\n")
        print("备份:", os.path.basename(dst), os.path.getsize(dst), "sha", h)
    except Exception as e:
        print("备份失败（忽略）:", e)


if __name__ == "__main__":
    main()
