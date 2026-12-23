import re
import sys
from pathlib import Path

ROOT = Path(sys.argv[1] if len(sys.argv) > 1 else Path(__file__).resolve().parents[2])

BRIDGES = [
    {
        "prefix": "Java_app_absentmotion_pc_engine_DesktopNative_",
        "sources": ["pc/native/desktop_jni.cpp", "pc/native/priority.cpp", "pc/native/video_ffamp.cpp", "macos/native/faces.mm", "macos/native/subjects.mm"],
        "kotlin": "pc/src/main/kotlin/app/absentmotion/pc/engine/DesktopNative.kt",
        "object": "DesktopNative",
        "package": "app.absentmotion.pc.engine",
        "visibility": "",
        "out": "ios/src/standins/kotlin/app/absentmotion/pc/engine/DesktopNative.kt",
        "imports": ["java.nio.ByteBuffer"],
        "skip": {"render"},
    },
    {
        "prefix": "Java_app_absentmotion_media_FfampNative_",
        "sources": ["pc/native/media_ffamp.cpp"],
        "kotlin": "pc/src/standins/kotlin/app/absentmotion/media/FfampEngine.kt",
        "object": "FfampNative",
        "package": "app.absentmotion.media",
        "visibility": "internal ",
        "out": "ios/src/standins/kotlin/app/absentmotion/media/FfampNative.kt",
        "imports": [],
        "skip": set(),
    },
    {
        "prefix": "Java_app_absentmotion_audio_NativeFx_",
        "sources": ["shared/cpp/audio_fx_jni.cpp"],
        "kotlin": "shared/kotlin/app/absentmotion/audio/FxRack.kt",
        "object": "NativeFxJni",
        "package": "app.absentmotion.audio",
        "visibility": "internal ",
        "out": "ios/src/standins/kotlin/app/absentmotion/audio/NativeFxJni.kt",
        "imports": [],
        "skip": set(),
    },
]


def ai(name, source, kotlin, package="app.absentmotion.ai", skip=(), imports=()):
    return {
        "prefix": f"Java_{package.replace('.', '_')}_{name}_",
        "sources": [source],
        "kotlin": kotlin,
        "object": name + "Jni",
        "package": package,
        "visibility": "internal ",
        "out": f"ios/src/standins/kotlin/{package.replace('.', '/')}/{name}Jni.kt",
        "imports": list(imports),
        "skip": set(skip),
        "throws": True,
    }


BRIDGES += [
    ai("Whisper", "shared/cpp/whisper_jni.cpp", "shared/kotlin/app/absentmotion/ai/Captions.kt", imports=["java.util.function.IntConsumer"]),
    dict(ai("NoiseReduction", "shared/cpp/denoise_jni.cpp", "shared/kotlin/app/absentmotion/ai/NoiseReduction.kt"), sources=["shared/cpp/denoise_jni.cpp", "shared/cpp/dpdfnet_jni.cpp"]),
    ai("AiNative", "pc/native/ai_desktop.cpp", "shared/kotlin/app/absentmotion/ai/AiNative.kt", skip={"nativeCutout"}, imports=["android.graphics.Bitmap"]),
    ai("DeskAiNative", "pc/native/ai_desktop.cpp", "pc/src/standins/kotlin/app/absentmotion/ai/DeskAiNative.kt"),
    ai("BackgroundRemoval", "shared/cpp/absent_bg_jni.cpp", "pc/src/standins/kotlin/app/absentmotion/ai/DeskBackgroundRemoval.kt"),
    ai("FaceDetector", "shared/cpp/faces_jni.cpp", "shared/kotlin/app/absentmotion/media/FaceDetector.kt", "app.absentmotion.media"),
    ai("MotionTracker", "shared/cpp/tracker_jni.cpp", "shared/kotlin/app/absentmotion/media/MotionTracker.kt", "app.absentmotion.media"),
    ai("ObjectTracker", "shared/cpp/faces_jni.cpp", "shared/kotlin/app/absentmotion/media/ObjectTracker.kt", "app.absentmotion.media"),
]


def c_functions(bridge):
    found = {}
    for source in bridge["sources"]:
        text = (ROOT / source).read_text()
        pattern = r"JNIEXPORT\s+(\w+)\s+JNICALL\s+(?:JNI\((\w+)\)|" + bridge["prefix"] + r"(\w+))\s*\(([^)]*)\)"
        for m in re.finditer(pattern, text, re.S):
            ret, a, b, args = m.groups()
            name = a or b
            if name in found or name in bridge["skip"] and bridge.get("throws"):
                continue
            params = []
            for n, part in enumerate(p.strip() for p in " ".join(args.split()).split(",")):
                tokens = part.replace("*", "* ").split()
                params.append(" ".join(tokens) if len(tokens) > 1 else f"{tokens[0]} a{n}")
            found[name] = f"{ret} {bridge['prefix']}{name}({', '.join(params)});"
    return found


def kotlin_externs(bridge):
    text = (ROOT / bridge["kotlin"]).read_text()
    if bridge["object"] == "FfampNative":
        text = text[text.index("internal object FfampNative"):]
        text = text[: text.index("\n}\n") + 1]
    return re.findall(r"external fun (\w+)\((.*?)\)(?::\s*([\w<>?, ]+))?\n", text, re.S)


def split_params(params):
    out, depth, current = [], 0, ""
    for c in params:
        if c in "<(":
            depth += 1
        if c in ">)":
            depth -= 1
        if c == "," and depth == 0:
            out.append(current.strip())
            current = ""
        else:
            current += c
    if current.strip():
        out.append(current.strip())
    return out


ARG = {"String": "s", "ByteArray": "b", "IntArray": "i", "LongArray": "l", "FloatArray": "f", "DoubleArray": "d", "Array<String>": "strings"}
RESULT = {"String": "jniText", "ByteArray": "jniBytes", "FloatArray": "jniFloats", "DoubleArray": "jniDoubles", "LongArray": "jniLongs", "IntArray": "jniInts"}
EMPTY = {"String": '""', "ByteArray": "ByteArray(0)", "FloatArray": "FloatArray(0)", "DoubleArray": "DoubleArray(0)", "LongArray": "LongArray(0)", "IntArray": "IntArray(0)"}
STUB = {"Unit": "Unit", "Boolean": "false", "Int": "0", "Long": "0L", "Float": "0f", "Double": "0.0"}


def wrapper(bridge, name, params, ret, exists):
    ret = (ret or "Unit").strip()
    signature = f"    fun {name}({params}): {ret}"
    if not exists or name in bridge["skip"]:
        value = "null" if ret.endswith("?") else STUB.get(ret, EMPTY.get(ret))
        return f"{signature} = {value}"
    args, boxed = ["jniEnv", "null"], False
    for p in split_params(params):
        pname, ptype = [x.strip() for x in p.split("=")[0].split(":", 1)]
        base = ptype.rstrip("?")
        if base in ARG:
            args.append(f"{ARG[base]}({pname})")
            boxed = True
        elif base == "Boolean":
            args.append(f"{pname}.jni()")
        elif base == "FfampProgress":
            args.append(f"step({pname}::step)")
            boxed = True
        elif base == "IntConsumer":
            args.append(f"step {{ {pname}.accept(it.toInt()); true }}")
            boxed = True
        else:
            args.append(pname)
    call = f"{bridge['prefix']}{name}({', '.join(args)})"
    base = ret.rstrip("?")
    if base in RESULT:
        call = f"{RESULT[base]}({call})" + ("" if ret.endswith("?") else f" ?: {EMPTY[base]}")
    elif base == "Boolean":
        call = f"{call}.jni()"
    body = f"jni {{ {call} }}" if boxed or bridge.get("throws") else call
    return f"{signature} = {body}"


def main():
    for bridge in BRIDGES:
        functions = c_functions(bridge)
        header = ROOT / "ios/native" / ("am_" + bridge["object"].lower() + ".h")
        header.write_text("#pragma once\n\n#include <jni.h>\n\n#ifdef __cplusplus\nextern \"C\" {\n#endif\n\n" + "\n".join(functions.values()) + "\n\n#ifdef __cplusplus\n}\n#endif\n")
        lines = [
            "@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)",
            "",
            f"package {bridge['package']}",
            "",
            "import app.absentmotion.ios.*",
            "import app.absentmotion.ios.engine.*",
            *[f"import {i}" for i in bridge["imports"]],
            "",
            f"{bridge['visibility']}object {bridge['object']} {{",
        ]
        for name, params, ret in kotlin_externs(bridge):
            lines.append(wrapper(bridge, name, " ".join(params.split()), ret, name in functions))
        lines.append("}")
        (ROOT / bridge["out"]).parent.mkdir(parents=True, exist_ok=True)
        (ROOT / bridge["out"]).write_text("\n".join(lines) + "\n")
        print(f"{bridge['object']}: {len(functions)} native calls")


main()
