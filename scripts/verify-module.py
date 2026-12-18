#!/usr/bin/env python3
"""Cloud-only APK packaging without external OEM inputs."""
import struct
import sys
import zipfile


def dex_contract(blob):
    assert blob.startswith(b"dex\n"), "not a standard DEX"
    def u32(offset):
        return struct.unpack_from("<I", blob, offset)[0]
    def leb(offset):
        result = shift = 0
        while True:
            value = blob[offset]
            offset += 1
            result |= (value & 127) << shift
            if value < 128:
                return result, offset
            shift += 7
    strings = []
    for i in range(u32(56)):
        offset = u32(u32(60) + i * 4)
        _, offset = leb(offset)
        strings.append(blob[offset:blob.index(0, offset)].decode("utf-8", errors="replace"))
    types = [strings[u32(u32(68) + i * 4)] for i in range(u32(64))]
    protos = []
    for i in range(u32(72)):
        offset = u32(76) + i * 12
        params = u32(offset + 8)
        args = "" if params == 0 else "".join(types[struct.unpack_from("<H", blob, params + 4 + j * 2)[0]] for j in range(u32(params)))
        protos.append("(" + args + ")" + types[u32(offset + 4)])
    methods = []
    for i in range(u32(88)):
        owner, proto, name = struct.unpack_from("<HHI", blob, u32(92) + i * 8)
        methods.append(types[owner] + "->" + strings[name] + protos[proto])
    classes, declared = set(), set()
    for i in range(u32(96)):
        offset = u32(100) + i * 32
        classes.add(types[u32(offset)])
        data = u32(offset + 24)
        if not data:
            continue
        counts = []
        for _ in range(4):
            value, data = leb(data)
            counts.append(value)
        for _ in range(counts[0] + counts[1]):
            _, data = leb(data)
            _, data = leb(data)
        for count in counts[2:]:
            index = 0
            for _ in range(count):
                diff, data = leb(data)
                _, data = leb(data)
                _, data = leb(data)
                index += diff
                declared.add(methods[index])
    return classes, declared


def apk_contract(path):
    classes, methods = set(), set()
    with zipfile.ZipFile(path) as archive:
        for name in archive.namelist():
            if name.startswith("classes") and name.endswith(".dex"):
                c, m = dex_contract(archive.read(name))
                classes.update(c)
                methods.update(m)
    return classes, methods


module = sys.argv[1]
classes, module_methods = apk_contract(module)
with zipfile.ZipFile(module) as archive:
    assert archive.read("META-INF/xposed/java_init.list").decode().strip() == "io.github.tinelese.nfccardcontrol.hook.NfcModule"
    assert set(archive.read("META-INF/xposed/scope.list").decode().split()) == {"com.miui.tsmclient", "system", "com.android.nfc"}
    props = dict(line.split("=", 1) for line in archive.read("META-INF/xposed/module.prop").decode().splitlines() if line)
    assert props == dict(minApiVersion="102", targetApiVersion="102", staticScope="true", autoHotReload="true")
assert "Lio/github/tinelese/nfccardcontrol/hook/NfcModule;" in classes
assert not any(c.startswith("Lio/github/libxposed/api/") for c in classes), "framework API was bundled"
assert not any(c.startswith("Lcom/miui/tsmclient/") for c in classes), "Xiaomi classes were bundled"
print("PASS: module entry, static scope, hot reload properties, compileOnly API, no bundled Xiaomi code")

