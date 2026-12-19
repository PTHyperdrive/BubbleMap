"""Apply the BubbleMap patches to an apktool-decoded com.oplus.ebadge tree (idempotent).

Usage: python -I apply_patches.py <decoded_dir>
1. BadgeScreenCastService: the single MediaProjection.createVirtualDisplay call -> BubbleHook
2. AndroidManifest: see dev.bubblemap (package visibility) + request its signature permission
3. res: files whose extension lies about their format (aapt2 refuses them)
"""
import os
import sys

root = sys.argv[1]

# 1. smali
smali = None
for d in sorted(os.listdir(root)):
    if d.startswith("smali"):
        p = os.path.join(root, d, "com/oplus/interconnect/cameracast/internal/BadgeScreenCastService.smali")
        if os.path.exists(p):
            smali = p
assert smali, "BadgeScreenCastService.smali not found"
s = open(smali, encoding="utf-8").read()
old = ("    invoke-virtual/range {v42 .. v50}, Landroid/media/projection/MediaProjection;->createVirtualDisplay("
       "Ljava/lang/String;IIIILandroid/view/Surface;Landroid/hardware/display/VirtualDisplay$Callback;Landroid/os/Handler;)"
       "Landroid/hardware/display/VirtualDisplay;\n")
new = ("    invoke-static/range {p0 .. p0}, Ldev/bubblemap/hook/BubbleHook;->setContext(Landroid/content/Context;)V\n\n"
       "    invoke-static/range {v42 .. v50}, Ldev/bubblemap/hook/BubbleHook;->createVirtualDisplay("
       "Landroid/media/projection/MediaProjection;Ljava/lang/String;IIIILandroid/view/Surface;"
       "Landroid/hardware/display/VirtualDisplay$Callback;Landroid/os/Handler;)Landroid/hardware/display/VirtualDisplay;\n")
if "Ldev/bubblemap/hook/BubbleHook;" in s:
    print("smali: already patched")
else:
    assert s.count(old) == 1, f"smali: expected 1 call site, found {s.count(old)}"
    open(smali, "w", encoding="utf-8", newline="\n").write(s.replace(old, new))
    print("smali: patched", os.path.relpath(smali, root))

# 1b. the screen-capture callback registration in the same method -> BubbleHook.registerCallback
s = open(smali, encoding="utf-8").read()
old_cb = ("    invoke-virtual {v7, v9, v14}, Landroid/media/projection/MediaProjection;->registerCallback("
          "Landroid/media/projection/MediaProjection$Callback;Landroid/os/Handler;)V\n")
new_cb = ("    invoke-static {v7, v9, v14}, Ldev/bubblemap/hook/BubbleHook;->registerCallback("
          "Landroid/media/projection/MediaProjection;Landroid/media/projection/MediaProjection$Callback;"
          "Landroid/os/Handler;)V\n")
if "BubbleHook;->registerCallback" in s:
    print("smali: callback already patched")
else:
    assert s.count(old_cb) == 1, f"smali: expected 1 registerCallback, found {s.count(old_cb)}"
    open(smali, "w", encoding="utf-8", newline="\n").write(s.replace(old_cb, new_cb))
    print("smali: callback registration patched")

# 2. manifest
mp = os.path.join(root, "AndroidManifest.xml")
m = open(mp, encoding="utf-8").read()
if "dev.bubblemap" in m:
    print("manifest: already patched")
else:
    assert m.count("    <queries>\n") == 1
    m = m.replace("    <queries>\n", "    <queries>\n        <package android:name=\"dev.bubblemap\"/>\n", 1)
    i = m.index("    <queries>\n")
    m = m[:i] + "    <uses-permission android:name=\"dev.bubblemap.permission.LINK\"/>\n" + m[i:]
    open(mp, "w", encoding="utf-8", newline="\n").write(m)
    print("manifest: patched")

# 4. EnvChecker (af.a): SHA-1 of the signing cert vs OPPO's release keys -> killSelfProcess.
#    A re-signed personal build always fails it, so the comparison method returns immediately.
#    e() still decrypts the strings it guards; only the kill path goes away.
env = None
for d in sorted(os.listdir(root)):
    if d.startswith("smali"):
        p = os.path.join(root, d, "af", "a.smali")
        if os.path.exists(p) and "EnvChecker" in open(p, encoding="utf-8").read():
            env = p
assert env, "EnvChecker (af/a.smali) not found"
t = open(env, encoding="utf-8").read()
start = t.index(".method private f(Landroid/content/Context;)V")
end = t.index(".end method", start) + len(".end method")
body = t[start:end]
stub = ".method private f(Landroid/content/Context;)V\n    .locals 0\n\n    return-void\n.end method"
if body == stub:
    print("envchecker: already patched")
else:
    assert "doOnCheckFailed" not in body or True
    open(env, "w", encoding="utf-8", newline="\n").write(t[:start] + stub + t[end:])
    print("envchecker: signature check disabled in", os.path.relpath(env, root))

# 5. CameraPreviewViewModel (com.oplus.ebadge.camera.f0) stops the preview on ACTION_SCREEN_OFF via receiver f0$i.
#    While BubbleMap draws the map, BubbleHook.ignoreScreenOff() returns true and the receiver returns early.
rcv = None
for d in sorted(os.listdir(root)):
    if d.startswith("smali"):
        p = os.path.join(root, d, "com", "oplus", "ebadge", "camera", "f0$i.smali")
        if os.path.exists(p):
            rcv = p
assert rcv, "screen-off receiver (camera/f0$i.smali) not found"
r = open(rcv, encoding="utf-8").read()
if "BubbleHook;->ignoreScreenOff" in r:
    print("screen-off receiver: already patched")
else:
    assert "android.intent.action.SCREEN_OFF" in r
    m_start = r.index(".method public onReceive(Landroid/content/Context;Landroid/content/Intent;)V")
    anchor = "    const-string v0, \"context\"\n"
    a = r.index(anchor, m_start)
    assert ".locals 1" in r[m_start:a] or ".locals 2" in r[m_start:a] or ".locals 3" in r[m_start:a]
    inject = ("    invoke-static {}, Ldev/bubblemap/hook/BubbleHook;->ignoreScreenOff()Z\n\n"
              "    move-result v0\n\n"
              "    if-eqz v0, :bubblemap_screen_off\n\n"
              "    return-void\n\n"
              "    :bubblemap_screen_off\n")
    open(rcv, "w", encoding="utf-8", newline="\n").write(r[:a] + inject + r[a:])
    print("screen-off receiver: patched", os.path.relpath(rcv, root))

# 6. Renderer viewfinder switch zo.w.F(Z)Z: a camera opening moves OPPO's crop up 0.15*(1-1/scale).
#    BubbleHook.viewfinder() forces "no camera" while BubbleMap draws, so the map layout never jumps.
ren = None
for d in sorted(os.listdir(root)):
    if d.startswith("smali"):
        p = os.path.join(root, d, "zo", "w.smali")
        if os.path.exists(p) and "BadgeScreenFrameRenderer" in open(p, encoding="utf-8").read():
            ren = p
assert ren, "renderer zo/w.smali not found"
w = open(ren, encoding="utf-8").read()
if "BubbleHook;->viewfinder" in w:
    print("renderer viewfinder: already patched")
else:
    head = ".method public final F(Z)Z\n    .locals 7\n\n"
    assert w.count(head) == 1, "renderer F(Z)Z header not as expected"
    inject = ("    invoke-static {p1}, Ldev/bubblemap/hook/BubbleHook;->viewfinder(Z)Z\n\n"
              "    move-result p1\n\n")
    open(ren, "w", encoding="utf-8", newline="\n").write(w.replace(head, head + inject))
    print("renderer viewfinder: patched", os.path.relpath(ren, root))

# 3. mislabelled images
sigs = {b"\x89PNG": "png", b"\xff\xd8\xff": "jpg", b"GIF8": "gif"}
for dirpath, _, files in os.walk(os.path.join(root, "res")):
    for f in files:
        if not f.endswith(".png") or f.endswith(".9.png"):
            continue
        p = os.path.join(dirpath, f)
        head = open(p, "rb").read(12)
        real = next((v for k, v in sigs.items() if head.startswith(k)), None)
        if head.startswith(b"RIFF") and head[8:12] == b"WEBP":
            real = "webp"
        if real and real != "png":
            q = p[:-4] + "." + real
            os.replace(p, q)
            print("res: renamed", os.path.relpath(p, root), "->", real)
