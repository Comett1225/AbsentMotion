import json
import os
import shutil
import sys
import tempfile
import threading
import time
import unittest
import urllib.request
from pathlib import Path

HERE = Path(__file__).resolve().parent
MCP_DIR = HERE.parent
REPO = MCP_DIR.parents[1]
if str(MCP_DIR) not in sys.path:
    sys.path.insert(0, str(MCP_DIR))

from amcp import REGISTRY, VERSION
from amcp.core import ToolError
from amcp.server import Server, make_handler, serve_http

ROOT = REPO
WORK = ROOT / "build" / "mcp" / "test" / "work"
BACKUPS = {}


def call(tool, /, **args):
    response = REGISTRY.call(tool, args, ROOT)
    if not response.get("ok"):
        raise AssertionError(f"{name} failed: {response}")
    return response["result"]


def raw_call(name, args):
    return REGISTRY.call(name, args, ROOT)


def fresh_scene(name="audit", target=None):
    source = ROOT / "testdata" / "scenes" / f"{name}.xml"
    if target is None:
        target = WORK / "scenes" / f"{name}_{time.time_ns()}.xml"
    target.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(source, target)
    return target.relative_to(ROOT).as_posix()


def make_image(path, color=(220, 80, 60), size=(96, 96), shape=True):
    from PIL import Image, ImageDraw
    path = ROOT / path
    path.parent.mkdir(parents=True, exist_ok=True)
    image = Image.new("RGBA", size, color + (255,))
    if shape:
        draw = ImageDraw.Draw(image)
        draw.rectangle([size[0] // 4, size[1] // 4, size[0] * 3 // 4, size[1] * 3 // 4], fill=(40, 120, 220, 255))
    image.save(path)
    return path.relative_to(ROOT).as_posix()


def setUpModule():
    WORK.mkdir(parents=True, exist_ok=True)
    (WORK / "scenes").mkdir(parents=True, exist_ok=True)
    for name in ("version.properties", "CHANGELOG.md", "shared/res/values/strings.xml"):
        BACKUPS[name] = (ROOT / name).read_bytes()
    for fixture in ("audit", "easing", "media", "shapes", "styles", "text"):
        shutil.copyfile(ROOT / "testdata" / "scenes" / f"{fixture}.xml", WORK / "scenes" / f"{fixture}.xml")
    make_image("build/mcp/test/work/img_a.png", (200, 60, 60))
    make_image("build/mcp/test/work/img_b.png", (60, 160, 90))
    make_image("build/mcp/test/work/img_solid.png", (120, 120, 120), shape=False)


def tearDownModule():
    for name, data in BACKUPS.items():
        (ROOT / name).write_bytes(data)


class RepoToolsTest(unittest.TestCase):
    def test_repo_root(self):
        result = call("repo.root", verbose=True)
        self.assertIn("root", result)

    def test_repo_list_files(self):
        result = call("repo.list_files", base="shared/kotlin", pattern="*.kt", recursive=True, limit=5)
        self.assertGreater(result["count"], 0)

    def test_repo_read_text(self):
        result = call("repo.read_text", path="version.properties", offset=1, limit=5)
        self.assertIn("versionName", json.dumps(result))

    def test_repo_write_text(self):
        path = f"build/mcp/test/work/note_{time.time_ns()}.txt"
        result = call("repo.write_text", path=path, content="hello\n")
        self.assertTrue(result["changed"])

    def test_repo_apply_patch(self):
        path = "build/mcp/test/work/patch.txt"
        call("repo.write_text", path=path, content="alpha beta gamma\n")
        result = call("repo.apply_patch", path=path, edits=[{"old": "beta", "new": "delta"}])
        self.assertEqual(result["applied"], 1)
        self.assertIn("delta", call("repo.read_text", path=path)["text"])

    def test_repo_search_text(self):
        result = call("repo.search_text", query="AbsentMotion", path="version.properties", limit=5)
        self.assertIn("count", result)

    def test_repo_search_symbol(self):
        result = call("repo.search_symbol", query="Scene", limit=5)
        self.assertIn("count", result)

    def test_repo_index_build(self):
        result = call("repo.index_build", force=False)
        self.assertGreater(result["files"], 10)

    def test_repo_index_status(self):
        call("repo.index_build")
        result = call("repo.index_status")
        self.assertTrue(result["exists"])

    def test_repo_symbol_index(self):
        call("repo.index_build")
        result = call("repo.symbol_index", language="kotlin", kind="class", prefix="shared/kotlin", limit=5)
        self.assertIn("count", result)

    def test_repo_definitions(self):
        result = call("repo.definitions", name="Scene")
        self.assertGreater(result["count"], 0)

    def test_repo_references(self):
        result = call("repo.references", name="Scene", limit=5)
        self.assertIn("count", result)

    def test_repo_call_graph(self):
        result = call("repo.call_graph", name="main", direction="both", limit=5)
        self.assertIn("callers", result)

    def test_repo_module_of(self):
        result = call("repo.module_of", path="shared/kotlin/app/absentmotion/model/Scene.kt")
        self.assertEqual(result["module"], "shared/kotlin")

    def test_repo_modules(self):
        result = call("repo.modules")
        self.assertGreater(len(result["modules"]), 3)

    def test_repo_owners(self):
        result = call("repo.owners", paths=["shared/kotlin/app/absentmotion/model/Scene.kt"])
        self.assertEqual(result["paths"][0]["module"], "shared/kotlin")

    def test_repo_tree(self):
        result = call("repo.tree", base="tools/mcp", depth=2, limit=50)
        self.assertGreater(len(result["entries"]), 3)

    def test_repo_file_info(self):
        result = call("repo.file_info", path="version.properties")
        self.assertGreater(result["size"], 0)

    def test_repo_diff(self):
        result = call("repo.diff", stat_only=True)
        self.assertIn("status", result)

    def test_repo_log(self):
        result = call("repo.log", count=3)
        self.assertIn("commits", result)

    def test_repo_status(self):
        result = call("repo.status")
        self.assertIn("changes", result)

    def test_repo_dependencies(self):
        result = call("repo.dependencies", path="tools/mcp/amcp/server.py", group=False)
        self.assertIn("imports", result)

    def test_repo_markers(self):
        result = call("repo.markers", path="tools/mcp", limit=5)
        self.assertIn("hits", result)

    def test_repo_capabilities_summary(self):
        result = call("repo.capabilities_summary", refresh=False)
        self.assertIn("languages", result)

    def test_repo_checksum(self):
        result = call("repo.checksum", path="version.properties", pattern="")
        self.assertIn("files", result)

    def test_repo_symbol_at(self):
        result = call("repo.symbol_at", path="tools/mcp/amcp/server.py", line=40)
        self.assertIn("symbol", result)


class BuildToolsTest(unittest.TestCase):
    def test_build_workflows(self):
        result = call("build.workflows")
        self.assertGreater(result["count"], 0)

    def test_build_workflow_jobs(self):
        result = call("build.workflow_jobs", workflow="build.yml")
        self.assertIn("jobs", result)

    def test_build_plan(self):
        result = call("build.plan", target="foss-apk", platform="linux")
        self.assertIn("command", result)

    def test_build_run_check(self):
        result = call("build.run_check", check="comment_check", timeout=120)
        self.assertEqual(result["returncode"], 0)

    def test_build_parse_gradle_log(self):
        result = call("build.parse_gradle_log", path="build/mcp/test/work/gradle.log", text="FAILURE: Build failed\n> Task :app:test FAILED\n3 tests completed, 1 failed\n")
        self.assertEqual(result["result"], "failed")

    def test_build_parse_cmake_log(self):
        result = call("build.parse_cmake_log", path="build/mcp/test/work/cmake.log", text="src/a.cpp:5:3: error: expected ';' before '}' token\nsrc/b.cpp:7:1: warning: unused\n")
        self.assertGreaterEqual(result["error_count"], 1)

    def test_build_parse_junit(self):
        path = "build/mcp/test/work/junit.xml"
        (ROOT / path).write_text('<testsuites><testsuite name="s" tests="2" failures="1"><testcase name="a"/><testcase name="b"><failure message="boom"/></testcase></testsuite></testsuites>', encoding="utf-8")
        result = call("build.parse_junit", path=path)
        self.assertEqual(result["failed"], 1)

    def test_build_tool_checks(self):
        result = call("build.tool_checks", filter="comment")
        self.assertGreater(result["count"], 0)

    def test_build_cpp_sources(self):
        result = call("build.cpp_sources", filter="shared/cpp")
        self.assertGreater(result["count"], 0)

    def test_build_cmake_targets(self):
        result = call("build.cmake_targets", path=".")
        self.assertIn("targets", result)

    def test_build_kt_sources(self):
        result = call("build.kt_sources", tests=False, limit=10)
        self.assertIn("files", result)

    def test_build_dependency_versions(self):
        result = call("build.dependency_versions")
        self.assertIn("versions", result)

    def test_build_sdk_versions(self):
        result = call("build.sdk_versions")
        self.assertIn("compileSdk", result)

    def test_build_artifacts(self):
        result = call("build.artifacts", limit=10)
        self.assertIn("artifacts", result)

    def test_build_log_tail(self):
        path = "build/mcp/test/work/tail.log"
        (ROOT / path).write_text("\n".join(f"line {i}" for i in range(20)), encoding="utf-8")
        result = call("build.log_tail", path=path, lines=5)
        self.assertEqual(len(result["lines"]), 5)

    def test_build_error_summary(self):
        path = "build/mcp/test/work/tail_summary.log"
        (ROOT / path).parent.mkdir(parents=True, exist_ok=True)
        (ROOT / path).write_text("line 1\nerror: boom\nwarning: hiss\nBUILD FAILED\n", encoding="utf-8")
        result = call("build.error_summary", path=path, limit=5)
        self.assertIn("groups", result)

    def test_build_test_count(self):
        result = call("build.test_count", filter="kotlin")
        self.assertGreater(result["tests"], 0)

    def test_build_windows_steps(self):
        result = call("build.windows_steps")
        self.assertIn("steps", result)

    def test_build_check_suite(self):
        result = call("build.check_suite", checks=["comment_check"], store=True)
        self.assertIn("passed", result)

    def test_build_gradle_modules(self):
        result = call("build.gradle_modules")
        self.assertIn("modules", result)

    def test_build_native_libs(self):
        result = call("build.native_libs")
        self.assertIn("cmake_files", result)

    def test_build_python_env(self):
        result = call("build.python_env")
        self.assertIn("python", result)


class EffectsToolsTest(unittest.TestCase):
    def test_effects_list(self):
        result = call("effects.list", limit=5)
        self.assertEqual(len(result["effects"]), 5)

    def test_effects_get(self):
        result = call("effects.get", key="offset")
        self.assertEqual(result["id"], "offset")

    def test_effects_search(self):
        result = call("effects.search", query="shake", limit=5)
        self.assertGreater(result["count"], 0)

    def test_effects_categories(self):
        result = call("effects.categories")
        self.assertIn("categories", result)

    def test_effects_params(self):
        result = call("effects.params", key="offset")
        self.assertGreater(len(result["params"]), 0)

    def test_effects_param_schema(self):
        result = call("effects.param_schema", key="offset")
        self.assertIn("schema", result)

    def test_effects_validate(self):
        result = call("effects.validate", key="offset", compile_shader=True)
        self.assertTrue(result["valid"])

    def test_effects_registry(self):
        result = call("effects.registry", limit=10)
        self.assertEqual(len(result["registry"]), 10)

    def test_effects_compat_matrix(self):
        result = call("effects.compat_matrix", limit=10)
        self.assertIn("rows", result)

    def test_effects_compat_missing(self):
        result = call("effects.compat_missing", limit=10)
        self.assertIn("missing", result)

    def test_effects_vendor_summary(self):
        result = call("effects.vendor_summary")
        self.assertIn("vendors", result)

    def test_effects_shader_stats(self):
        result = call("effects.shader_stats", check_unique=False)
        self.assertGreater(result["shader_effects"], 150)

    def test_effects_shader_compile(self):
        result = call("effects.shader_compile", key="offset")
        self.assertTrue(result["compiled"])

    def test_effects_set_param(self):
        result = call("effects.set_param", key="offset", param="style", value=0, dry_run=True)
        self.assertTrue(result["changed"])

    def test_effects_find_by_param(self):
        result = call("effects.find_by_param", param="amount", min=1, limit=5)
        self.assertGreater(result["count"], 0)

    def test_effects_alias_lookup(self):
        result = call("effects.alias_lookup", query="hue")
        self.assertIn("matches", result)

    def test_effects_new_template(self):
        result = call("effects.new_template", key="demo_custom", name="Demo Custom")
        self.assertEqual(result["definition"]["id"], "demo_custom")

    def test_effects_lint(self):
        result = call("effects.lint", limit=5)
        self.assertEqual(result["errors"], 0)
        self.assertTrue(result["valid"])

    def test_effects_thumb_info(self):
        result = call("effects.thumb_info", key="offset")
        self.assertTrue(result["exists"])

    def test_effects_groups(self):
        result = call("effects.groups")
        self.assertIn("groups", result)

    def test_effects_index_check(self):
        result = call("effects.index_check")
        self.assertTrue(result["consistent"])

    def test_effects_similar(self):
        result = call("effects.similar", key="offset", limit=5)
        self.assertIn("similar", result)

    def test_effects_schema_bundle(self):
        result = call("effects.schema_bundle", keys=["offset"], limit=2)
        self.assertIn("schemas", result)


class SceneToolsTest(unittest.TestCase):
    def test_scene_parse(self):
        result = call("scene.parse", path="testdata/scenes/audit.xml")
        self.assertGreater(result["layer_count"], 0)

    def test_scene_validate(self):
        result = call("scene.validate", path="testdata/scenes/audit.xml")
        self.assertIn("valid", result)

    def test_scene_emit(self):
        path = fresh_scene("shapes")
        result = call("scene.emit", path=path)
        self.assertIn("bytes", result)

    def test_scene_to_json(self):
        path = fresh_scene("text")
        result = call("scene.to_json", path=path, out="build/mcp/test/work/scene.json")
        self.assertGreater(result["bytes"], 0)

    def test_scene_from_json(self):
        model = call("scene.to_json", path="testdata/scenes/text.xml")
        result = call("scene.from_json", inline=model, out="build/mcp/test/work/from_json.xml")
        self.assertTrue(result["layers"] > 0)

    def test_scene_metadata(self):
        result = call("scene.metadata", path="testdata/scenes/audit.xml")
        self.assertIn("width", result)

    def test_scene_set_metadata(self):
        path = fresh_scene("audit")
        result = call("scene.set_metadata", path=path, title="Renamed", width=1280)
        self.assertEqual(result["updated"]["title"], "Renamed")

    def test_scene_layers(self):
        result = call("scene.layers", path="testdata/scenes/audit.xml")
        self.assertEqual(result["count"], 9)

    def test_scene_layer(self):
        result = call("scene.layer", path="testdata/scenes/audit.xml", layer="4002")
        self.assertEqual(result["id"], "4002")

    def test_scene_add_shape(self):
        path = fresh_scene("shapes")
        result = call("scene.add_shape", path=path, kind="circle", label="New circle")
        self.assertIn("layer_id", result)

    def test_scene_add_text(self):
        path = fresh_scene("text")
        result = call("scene.add_text", path=path, content="Hello")
        self.assertIn("layer_id", result)

    def test_scene_add_media(self):
        path = fresh_scene("media")
        result = call("scene.add_media", path=path, uri="testdata/media/test-image.jpg")
        self.assertIn("layer_id", result)

    def test_scene_remove_layer(self):
        path = fresh_scene("shapes")
        result = call("scene.remove_layer", path=path, layer="1001")
        self.assertEqual(result["removed"], "1001")

    def test_scene_duplicate_layer(self):
        path = fresh_scene("audit")
        result = call("scene.duplicate_layer", path=path, layer="4002")
        self.assertNotEqual(result["layer_id"], "4002")

    def test_scene_trim_layer(self):
        path = fresh_scene("audit")
        result = call("scene.trim_layer", path=path, layer="4002", start_ms=500, end_ms=2500)
        self.assertEqual(result["start_ms"], 500)
        self.assertEqual(result["end_ms"], 2500)
        self.assertEqual(result["duration_ms"], 2000)

    def test_scene_trim_layer_clamps_end(self):
        path = fresh_scene("audit")
        result = call("scene.trim_layer", path=path, layer="4001", start_ms=-100, end_ms=999999)
        self.assertGreaterEqual(result["start_ms"], 0)
        self.assertEqual(result["end_ms"], 3015)

    def test_scene_trim_layer_rejects_empty_range(self):
        path = fresh_scene("audit")
        with self.assertRaises(ToolError):
            call("scene.trim_layer", path=path, layer="4002", start_ms=1000, end_ms=1000)

    def test_scene_split_layer(self):
        path = fresh_scene("audit")
        result = call("scene.split_layer", path=path, layer="4002", time_ms=1500)
        self.assertNotEqual(result["right_id"], "4002")
        self.assertEqual(result["left_range"], [0, 1500])
        self.assertEqual(result["right_range"], [1500, 3015])
        left = call("scene.layer", path=result["path"], layer="4002")
        self.assertEqual(int(left["start"]), 0)
        self.assertEqual(int(left["end"]), 1500)

    def test_scene_split_layer_rejects_outside_range(self):
        path = fresh_scene("audit")
        with self.assertRaises(ToolError):
            call("scene.split_layer", path=path, layer="4002", time_ms=5000)

    def test_scene_reorder_layer(self):
        path = fresh_scene("audit")
        result = call("scene.reorder_layer", path=path, layer="4002", index=0)
        self.assertEqual(result["index"], 0)

    def test_scene_rename_layer(self):
        path = fresh_scene("audit")
        result = call("scene.rename_layer", path=path, layer="4002", label="Renamed layer")
        self.assertEqual(result["label"], "Renamed layer")

    def test_scene_set_transform(self):
        path = fresh_scene("audit")
        result = call("scene.set_transform", path=path, layer="4001", property="location", value=[10, 20])
        self.assertEqual(result["property"], "location")

    def test_scene_transform(self):
        result = call("scene.transform", path="testdata/scenes/audit.xml", layer="4002")
        self.assertGreater(len(result["transform"]), 0)

    def test_scene_keyframes(self):
        result = call("scene.keyframes", path="testdata/scenes/easing.xml")
        self.assertGreater(result["count"], 0)

    def test_scene_add_keyframe(self):
        path = fresh_scene("audit")
        result = call("scene.add_keyframe", path=path, layer="4001", target="opacity", t=0.5, value=0.5, ease="linear()")
        self.assertAlmostEqual(result["t"], 0.5)

    def test_scene_remove_keyframe(self):
        path = fresh_scene("audit")
        call("scene.add_keyframe", path=path, layer="4001", target="opacity", t=0.25, value=0.7)
        result = call("scene.remove_keyframe", path=path, layer="4001", target="opacity", t=0.25)
        self.assertEqual(result["removed"], 1)

    def test_scene_easing(self):
        result = call("scene.easing", path="testdata/scenes/easing.xml")
        self.assertGreater(result["count"], 0)

    def test_scene_set_easing(self):
        path = fresh_scene("audit")
        call("scene.add_keyframe", path=path, layer="4001", target="opacity", t=0.4, value=0.6)
        result = call("scene.set_easing", path=path, layer="4001", target="opacity", t=0.4, ease="easeInOut")
        self.assertEqual(result["ease"], "easeInOut")

    def test_scene_effects(self):
        path = fresh_scene("audit")
        call("scene.add_effect", path=path, layer="4001", key="offset")
        result = call("scene.effects", path=path)
        self.assertEqual(result["count"], 1)

    def test_scene_add_effect(self):
        path = fresh_scene("audit")
        result = call("scene.add_effect", path=path, layer="4001", key="offset", overrides={"offset": [20, 30]})
        self.assertEqual(result["effect_id"], "absent.offset")

    def test_scene_remove_effect(self):
        path = fresh_scene("audit")
        call("scene.add_effect", path=path, layer="4001", key="offset")
        result = call("scene.remove_effect", path=path, layer="4001", index=0)
        self.assertEqual(result["removed"], "absent.offset")

    def test_scene_set_effect_property(self):
        path = fresh_scene("audit")
        call("scene.add_effect", path=path, layer="4001", key="offset")
        result = call("scene.set_effect_property", path=path, layer="4001", effect="offset", property="offset", value=[15, 25])
        self.assertEqual(result["property"], "offset")

    def test_scene_effect_properties(self):
        path = fresh_scene("audit")
        call("scene.add_effect", path=path, layer="4001", key="offset")
        result = call("scene.effect_properties", path=path, layer="4001", index=0)
        self.assertGreater(len(result["properties"]), 0)

    def test_scene_blend_modes(self):
        result = call("scene.blend_modes")
        self.assertIn("multiply", result["modes"])

    def test_scene_set_blend_mode(self):
        path = fresh_scene("audit")
        result = call("scene.set_blend_mode", path=path, layer="4001", mode="screen")
        self.assertEqual(result["mode"], "screen")

    def test_scene_find(self):
        path = fresh_scene("audit")
        result = call("scene.find", path=path, tag="shape")
        self.assertGreater(result["count"], 0)

    def test_scene_stats(self):
        result = call("scene.stats", path="testdata/scenes/shapes.xml")
        self.assertGreater(result["layer_count"], 0)

    def test_scene_media_refs(self):
        result = call("scene.media_refs", path="testdata/scenes/media.xml")
        self.assertIn("references", result)

    def test_scene_remap_media(self):
        path = fresh_scene("media")
        refs = call("scene.media_refs", path=path)["declarations"]
        uri = refs[0]["uri"]
        result = call("scene.remap_media", path=path, uri=uri, new_uri=uri + ".new")
        self.assertGreater(result["changes"], 0)

    def test_scene_timeline_range(self):
        result = call("scene.timeline_range", path="testdata/scenes/audit.xml")
        self.assertIn("frames", result)

    def test_scene_merge(self):
        path = fresh_scene("audit")
        result = call("scene.merge", path=path, other="testdata/scenes/text.xml")
        self.assertGreater(len(result["added_layers"]), 0)

    def test_scene_check_effects(self):
        path = fresh_scene("audit")
        call("scene.add_effect", path=path, layer="4001", key="offset")
        result = call("scene.check_effects", path=path)
        self.assertEqual(result["total"], 1)

    def test_scene_registry_lookup(self):
        result = call("scene.registry_lookup", query="offset")
        self.assertEqual(result["resolved"], "offset")

    def test_scene_compat_report(self):
        path = fresh_scene("audit")
        call("scene.add_effect", path=path, layer="4001", key="offset")
        result = call("scene.compat_report", path=path)
        self.assertGreater(result["total"], 0)

    def test_scene_sanitize(self):
        path = fresh_scene("easing")
        result = call("scene.sanitize", path=path)
        self.assertIn("changes", result)

    def test_scene_create(self):
        result = call("scene.create", out=f"build/mcp/test/work/new_scene_{time.time_ns()}.xml", title="New")
        self.assertTrue(result["changed"])

    def test_scene_add_bookmark(self):
        path = fresh_scene("audit")
        result = call("scene.add_bookmark", path=path, t=12345)
        self.assertTrue(result["added"])

    def test_scene_parent_children(self):
        result = call("scene.parent_children", path="testdata/scenes/audit.xml")
        self.assertIn("roots", result)


class ReferenceToolsTest(unittest.TestCase):
    def test_reference_video_info(self):
        result = call("reference.video_info", path="testdata/media/test-video.mp4")
        self.assertGreater(result["frames"], 0)

    def test_reference_stills(self):
        result = call("reference.stills", path="testdata/media/test-video.mp4", out="build/mcp/test/work/stills", count=3)
        self.assertEqual(result["count"], 3)

    def test_reference_contact_sheet(self):
        call("reference.stills", path="testdata/media/test-video.mp4", out="build/mcp/test/work/sheet_src", count=3)
        result = call("reference.contact_sheet", path="build/mcp/test/work/sheet_src", out="build/mcp/test/work/sheet.png", count=3, columns=2)
        self.assertEqual(result["tiles"], 3)

    def test_reference_shot_list(self):
        result = call("reference.shot_list", path="testdata/media/test-video.mp4")
        self.assertGreaterEqual(result["shot_count"], 1)

    def test_reference_keyframes(self):
        result = call("reference.keyframes", path="testdata/media/test-video.mp4", out="build/mcp/test/work/keyframes")
        self.assertGreaterEqual(result["shots"], 1)

    def test_reference_frame_at(self):
        result = call("reference.frame_at", path="testdata/media/test-video.mp4", out="build/mcp/test/work/frame0.png", ms=100)
        self.assertGreaterEqual(result["frame"], 0)

    def test_reference_scene_score(self):
        result = call("reference.scene_score", path="testdata/media/test-video.mp4", limit=5)
        self.assertGreater(result["samples"], 0)

    def test_reference_image_info(self):
        result = call("reference.image_info", path="build/mcp/test/work/img_a.png")
        self.assertEqual(result["width"], 96)

    def test_reference_image_diff(self):
        result = call("reference.image_diff", a="build/mcp/test/work/img_a.png", b="build/mcp/test/work/img_a.png", threshold=0.9)
        self.assertTrue(result["passed"])

    def test_reference_ssim(self):
        result = call("reference.ssim", a="build/mcp/test/work/img_a.png", b="build/mcp/test/work/img_b.png", threshold=0.5)
        self.assertIn("ssim", result)

    def test_reference_psnr(self):
        result = call("reference.psnr", a="build/mcp/test/work/img_a.png", b="build/mcp/test/work/img_b.png")
        self.assertIn("psnr", result)

    def test_reference_diff_heatmap(self):
        result = call("reference.diff_heatmap", a="build/mcp/test/work/img_a.png", b="build/mcp/test/work/img_b.png", out="build/mcp/test/work/heat.png")
        self.assertGreater(result["mean_delta"], 0)

    def test_reference_crop(self):
        result = call("reference.crop", path="build/mcp/test/work/img_a.png", out="build/mcp/test/work/crop.png", width=32, height=32)
        self.assertEqual(result["width"], 32)

    def test_reference_resize(self):
        result = call("reference.resize", path="build/mcp/test/work/img_a.png", out="build/mcp/test/work/resize.png", width=48)
        self.assertEqual(result["width"], 48)

    def test_reference_palette(self):
        result = call("reference.palette", path="build/mcp/test/work/img_a.png", count=4)
        self.assertGreater(len(result["palette"]), 0)

    def test_reference_histogram(self):
        result = call("reference.histogram", path="build/mcp/test/work/img_a.png", buckets=8)
        self.assertEqual(len(result["histogram"]), 8)

    def test_reference_compare_dirs(self):
        call("reference.resize", path="build/mcp/test/work/img_a.png", out="build/mcp/test/work/dir_a/frame.png", width=64)
        call("reference.resize", path="build/mcp/test/work/img_b.png", out="build/mcp/test/work/dir_b/frame.png", width=64)
        result = call("reference.compare_dirs", a="build/mcp/test/work/dir_a", b="build/mcp/test/work/dir_b")
        self.assertEqual(result["frames"], 1)

    def test_reference_edges(self):
        result = call("reference.edges", path="build/mcp/test/work/img_a.png", out="build/mcp/test/work/edges.png")
        self.assertIn("mean_edge", result)


class RenderToolsTest(unittest.TestCase):
    def test_render_effect_frame(self):
        result = call("render.effect_frame", key="offset", out="build/mcp/test/work/r_frame.png", size=96)
        self.assertEqual(result["width"], 96)

    def test_render_effect_sheet(self):
        result = call("render.effect_sheet", keys=["offset", "vignette"], out="build/mcp/test/work/r_sheet.png", size=64)
        self.assertEqual(result["tiles"], 2)

    def test_render_effect_compare(self):
        result = call("render.effect_compare", key="vignette", out="build/mcp/test/work/r_compare.png", size=64)
        self.assertGreater(result["width"], 128)

    def test_render_effect_thumb(self):
        result = call("render.effect_thumb", key="offset", out="build/mcp/test/work/r_thumb.webp", size=64)
        self.assertEqual(result["size"], 64)

    def test_render_scene_frame(self):
        result = call("render.scene_frame", path="testdata/scenes/shapes.xml", out="build/mcp/test/work/r_scene.png", max_side=160)
        self.assertGreater(result["width"], 0)

    def test_render_scene_frames(self):
        result = call("render.scene_frames", path="testdata/scenes/audit.xml", out="build/mcp/test/work/r_frames", count=3, max_side=96, sheet="build/mcp/test/work/r_frames_sheet.png")
        self.assertEqual(result["count"], 3)

    def test_render_export_mp4(self):
        call("render.scene_frames", path="testdata/scenes/audit.xml", out="build/mcp/test/work/r_frames", count=3, max_side=96)
        result = call("render.export_mp4", frames="build/mcp/test/work/r_frames", out="build/mcp/test/work/r_out.mp4", fps=6)
        self.assertEqual(result["frames"], 3)

    def test_render_export_gif(self):
        call("render.scene_frames", path="testdata/scenes/audit.xml", out="build/mcp/test/work/r_frames", count=3, max_side=96)
        result = call("render.export_gif", frames="build/mcp/test/work/r_frames", out="build/mcp/test/work/r_out.gif", width=64)
        self.assertEqual(result["frames"], 3)

    def test_render_montage(self):
        result = call("render.montage", images=["build/mcp/test/work/img_a.png", "build/mcp/test/work/img_b.png"], out="build/mcp/test/work/r_montage.png", columns=2)
        self.assertEqual(result["tiles"], 2)

    def test_render_side_by_side(self):
        result = call("render.side_by_side", a="build/mcp/test/work/img_a.png", b="build/mcp/test/work/img_b.png", out="build/mcp/test/work/r_side.png")
        self.assertGreater(result["width"], 96)

    def test_render_text_card(self):
        result = call("render.text_card", out="build/mcp/test/work/r_card.png", text="AbsentMotion", width=200, height=100)
        self.assertEqual(result["width"], 200)

    def test_render_grid_overlay(self):
        result = call("render.grid_overlay", path="build/mcp/test/work/img_a.png", out="build/mcp/test/work/r_grid.png", spacing=24)
        self.assertEqual(result["spacing"], 24)

    def test_render_color_frame(self):
        result = call("render.color_frame", out="build/mcp/test/work/r_color.png", width=120, height=80, title="Hi")
        self.assertEqual(result["height"], 80)

    def test_render_param_sweep(self):
        result = call("render.param_sweep", key="vignette", param="strength", out="build/mcp/test/work/r_sweep.png", count=3, size=64)
        self.assertEqual(len(result["values"]), 3)


class CodegenToolsTest(unittest.TestCase):
    def test_codegen_effect_scaffold(self):
        result = call("codegen.effect_scaffold", key="demo_glow", name="Demo Glow", family="glow", workspace="build/mcp/test/work/ws")
        self.assertTrue(any(name.endswith("demo_glow.json") for name in result["files"]))
        definition = json.loads((ROOT / "build/mcp/test/work/ws/shared/assets/effects/demo_glow.json").read_text(encoding="utf-8"))
        self.assertTrue(definition["sksl"].startswith("uniform shader image;"))
        import skia
        self.assertIsNotNone(skia.RuntimeEffect.MakeForShader(definition["sksl"]))
        self.assertEqual(result["preview"], "rendered")
        self.assertTrue((ROOT / "build/mcp/test/work/ws/shared/assets/effects/thumb/demo_glow.webp").exists())

    def test_codegen_amtool_scaffold(self):
        result = call("codegen.amtool_scaffold", id="demo-tool", name="Demo Tool", out_dir="build/mcp/test/work/amtool")
        self.assertIn("package", result)
        self.assertTrue((ROOT / result["package"]).exists())

    def test_codegen_amtool_manifest(self):
        result = call("codegen.amtool_manifest", id="demo", name="Demo")
        self.assertEqual(result["manifest"]["id"], "demo")

    def test_codegen_amtool_zip(self):
        call("codegen.amtool_scaffold", id="zip-tool", name="Zip Tool", out_dir="build/mcp/test/work/amtool_zip", pack=False)
        result = call("codegen.amtool_zip", folder="build/mcp/test/work/amtool_zip/zip-tool", out="build/mcp/test/work/zip-tool.amtool")
        self.assertGreater(result["bytes"], 0)

    def test_codegen_sksl_effect(self):
        result = call("codegen.sksl_effect", family="distort")
        self.assertIn("half4 main", result["sksl"])

    def test_codegen_shader_variant(self):
        result = call("codegen.shader_variant", base="half4 main(float2 coord) {\n    return half4(1.0);\n}", seed=3)
        self.assertTrue(result["changed"])

    def test_codegen_scene_from_spec(self):
        spec = {"title": "Spec Scene", "width": 480, "height": 480, "totalTime": 1000, "layers": [{"type": "shape", "x": 240, "y": 240, "width": 120, "height": 120, "effects": [{"key": "vignette"}]}]}
        result = call("codegen.scene_from_spec", spec=spec, out="build/mcp/test/work/spec_scene.xml")
        self.assertEqual(result["count"], 1)

    def test_codegen_kotlin_test(self):
        result = call("codegen.kotlin_test", out="build/mcp/test/work/DemoTest.kt", class_name="DemoTest", tests=["works once", "works twice"])
        self.assertEqual(result["tests"], 2)

    def test_codegen_kotlin_data_class(self):
        result = call("codegen.kotlin_data_class", out="build/mcp/test/work/DemoData.kt", class_name="DemoData", fields=["id: String", "count: Int"])
        self.assertEqual(result["fields"], 2)

    def test_codegen_cpp_source(self):
        result = call("codegen.cpp_source", out_dir="build/mcp/test/work/cpp", name="demo_class")
        self.assertTrue((ROOT / result["header"]).exists())

    def test_codegen_cmake_snippet(self):
        result = call("codegen.cmake_snippet", target="demo", sources=["a.cpp", "b.cpp"])
        self.assertIn("add_library(demo static", result["snippet"])

    def test_codegen_i18n_add(self):
        path = ROOT / "build/mcp/test/work/strings.xml"
        path.write_text("<resources><string name=\"a\">A</string></resources>", encoding="utf-8")
        result = call("codegen.i18n_add", name="demo_string", value="Demo & <value>", path="build/mcp/test/work/strings.xml")
        self.assertTrue(result["added"])
        repeat = call("codegen.i18n_add", name="demo_string", value="Demo & <value>", path="build/mcp/test/work/strings.xml")
        self.assertFalse(repeat["added"])

    def test_codegen_i18n_missing(self):
        result = call("codegen.i18n_missing")
        self.assertIn("locales", result)

    def test_codegen_readme_effect(self):
        result = call("codegen.readme_effect", key="offset")
        self.assertIn("## Parameters", result["markdown"])

    def test_codegen_fixture_scene(self):
        result = call("codegen.fixture_scene", out="build/mcp/test/work/fixture_scene.xml", keys=["offset", "vignette"])
        self.assertEqual(len(result["layers"]), 1)


class ReleaseToolsTest(unittest.TestCase):
    def test_release_version_info(self):
        result = call("release.version_info")
        self.assertIn("versionName", result)

    def test_release_bump_version(self):
        result = call("release.bump_version", part="patch", dry_run=True)
        self.assertIn("new", result)

    def test_release_changelog_head(self):
        result = call("release.changelog_head", limit=2)
        self.assertGreater(result["count"], 0)

    def test_release_changelog_add(self):
        result = call("release.changelog_add", text="MCP test bullet unique", group="Added")
        self.assertTrue(result["added"])

    def test_release_notes(self):
        result = call("release.notes")
        self.assertIn("markdown", result)

    def test_release_manifest(self):
        result = call("release.manifest", out="build/mcp/test/work/manifest.json", artifacts=["version.properties"])
        self.assertEqual(len(result["artifacts"]), 1)

    def test_release_checksums(self):
        result = call("release.checksums", path="build/mcp/test/work/cpp", out="build/mcp/test/work/checksums.txt")
        self.assertGreater(result["files"], 0)

    def test_release_zip_dir(self):
        result = call("release.zip_dir", path="build/mcp/test/work/cpp", out="build/mcp/test/work/cpp.zip")
        self.assertGreater(result["bytes"], 0)

    def test_release_package_windows(self):
        app_dir = ROOT / "build/mcp/test/work/fake_app"
        app_dir.mkdir(parents=True, exist_ok=True)
        (app_dir / "AbsentMotion.exe").write_bytes(b"MZ")
        result = call("release.package_windows", app_dir="build/mcp/test/work/fake_app", out="build/mcp/test/work/fake_app.zip")
        self.assertTrue(result["exe"])

    def test_release_apk_info(self):
        import zipfile
        path = ROOT / "build/mcp/test/work/fake.apk"
        with zipfile.ZipFile(path, "w") as archive:
            archive.writestr("AndroidManifest.xml", "x")
            archive.writestr("classes.dex", "x")
            archive.writestr("lib/arm64-v8a/libfoo.so", "x")
        result = call("release.apk_info", path="build/mcp/test/work/fake.apk")
        self.assertTrue(result["has_manifest"])

    def test_release_publish_plan(self):
        result = call("release.publish_plan", target="windows")
        self.assertEqual(result["plans"][0]["target"], "windows")

    def test_release_whats_new(self):
        result = call("release.whats_new")
        self.assertIn("pages", result)

    def test_release_license_inventory(self):
        result = call("release.license_inventory")
        self.assertIn("files", result)

    def test_release_preflight(self):
        result = call("release.preflight", run_checks=False)
        self.assertIn("problems", result)

    def test_release_tag_plan(self):
        result = call("release.tag_plan")
        self.assertTrue(result["tag"].startswith("v"))

    def test_release_preflight_checks(self):
        result = call("release.preflight_checks")
        self.assertGreater(result["available"], 0)

    def test_release_store_result(self):
        result = call("release.store_result", name="demo_result", result={"ok": True})
        self.assertIn("path", result)


class DiscoveryToolsTest(unittest.TestCase):
    def test_recipe_list(self):
        result = call("recipe.list")
        self.assertGreater(result["count"], 0)

    def test_recipe_get(self):
        result = call("recipe.get", name="recreate_reference")
        self.assertIn("stages", result)

    def test_recipe_plan(self):
        result = call("recipe.plan", name="recreate_reference", args={"key": "offset", "reference": "build/mcp/test/work/img_a.png"})
        self.assertGreater(len(result["steps"]), 0)

    def test_recipe_run_recreate(self):
        source = make_image("build/mcp/test/work/rec_source.png", (180, 90, 60), (128, 128))
        call("render.effect_frame", key="vignette", out="build/mcp/test/work/rec_ref.png", source=source, size=128, params={"strength": 0.35})
        result = call("recipe.run", name="recreate_reference", args={"key": "vignette", "reference": "build/mcp/test/work/rec_ref.png", "source": source, "param": "strength", "threshold": 0.95, "budget": 8, "size": 64})
        self.assertTrue(result["passed"], result)
        self.assertGreaterEqual(result["final_ssim"], 0.95)
        self.assertGreater(result["iterations"], 5)

    def test_recipe_run_video(self):
        result = call("recipe.run", name="video_storyboard", args={"path": "testdata/media/test-video.mp4", "out": "build/mcp/test/work/recipe_video", "count": 3})
        self.assertEqual(result["shots"] >= 1, True)

    def test_recipe_run_scene_preview(self):
        result = call("recipe.run", name="scene_preview", args={"path": "testdata/scenes/audit.xml", "out": "build/mcp/test/work/recipe_scene", "count": 2})
        self.assertEqual(result["frames"], 2)

    def test_recipe_run_scene_effect(self):
        path = fresh_scene("audit")
        result = call("recipe.run", name="scene_effect_edit", args={"path": path, "layer": "4001", "key": "vignette", "overrides": {"strength": 0.5}, "out": "build/mcp/test/work/recipe_effect.png"})
        self.assertEqual(result["overrides"], 1)

    def test_recipe_run_scaffold(self):
        result = call("recipe.run", name="effect_scaffold", args={"key": "recipe_demo", "name": "Recipe Demo", "workspace": "build/mcp/test/work/recipe_ws"})
        self.assertTrue(result["valid"])

    def test_recipe_run_compare(self):
        result = call("recipe.run", name="reference_compare", args={"key": "offset", "reference": "build/mcp/test/work/img_a.png", "out": "build/mcp/test/work/recipe_compare", "size": 96})
        self.assertIn("diff", result)

    def test_capabilities_search(self):
        result = call("capabilities.search", query="scene effect", limit=5)
        self.assertGreater(result["count"], 0)

    def test_capabilities_list(self):
        result = call("capabilities.list", limit=10)
        self.assertEqual(len(result["tools"]), 10)

    def test_capabilities_groups(self):
        result = call("capabilities.groups")
        self.assertGreater(result["count"], 5)

    def test_capabilities_describe(self):
        result = call("capabilities.describe", name="scene.parse")
        self.assertEqual(result["name"], "scene.parse")

    def test_capabilities_manifest(self):
        result = call("capabilities.manifest")
        self.assertGreaterEqual(len(result["tools"]), 150)

    def test_capabilities_for_task(self):
        result = call("capabilities.for_task", task="recreate a reference effect with shader match")
        self.assertIn("recipe.plan", result["tools"])

    def test_capabilities_agents_configs(self):
        result = call("capabilities.agents_configs")
        for key in ("claude_code", "cursor", "opencode", "codex", "gemini_cli", "http"):
            self.assertIn(key, result)

    def test_runtime_ping(self):
        result = call("runtime.ping")
        self.assertTrue(result["pong"])

    def test_runtime_info(self):
        result = call("runtime.info")
        self.assertIn("stdio", result["transports"])

    def test_runtime_stats(self):
        result = call("runtime.stats")
        self.assertGreater(result["tools"], 0)

    def test_runtime_audit_tail(self):
        result = call("runtime.audit_tail", limit=3)
        self.assertIn("entries", result)


class ServerContractTest(unittest.TestCase):
    def test_every_tool_has_one_test(self):
        source = (HERE / "test_tools.py").read_text(encoding="utf-8")
        missing = []
        for tool in REGISTRY.list():
            suffix = tool.name.replace(".", "_")
            if f"def test_{suffix}(" not in source and f"def test_{suffix}_" not in source:
                missing.append(tool.name)
        self.assertEqual(missing, [])

    def test_schema_contract(self):
        self.assertGreaterEqual(len(REGISTRY.tools), 150)
        for tool in REGISTRY.list():
            self.assertEqual(tool.schema.get("type"), "object")
            self.assertTrue(tool.summary)
            self.assertTrue(callable(tool.handler))
            self.assertTrue(tool.handler.__name__)
        for name in ("scene.parse", "render.effect_frame", "recipe.run"):
            tool = REGISTRY.get(name)
            self.assertFalse(tool.schema.get("additionalProperties", True))

    def test_path_escape_rejected(self):
        with self.assertRaises(ToolError):
            REGISTRY.call("repo.read_text", {"path": "../outside.txt"}, ROOT)

    def test_unknown_tool_rejected(self):
        with self.assertRaises(ToolError):
            REGISTRY.call("missing.tool", {}, ROOT)

    def test_stdio_protocol(self):
        import subprocess
        requests = [
            {"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {"protocolVersion": "2025-06-18", "capabilities": {}, "clientInfo": {"name": "test", "version": "1"}}},
            {"jsonrpc": "2.0", "method": "notifications/initialized"},
            {"jsonrpc": "2.0", "id": 2, "method": "tools/list", "params": {}},
            {"jsonrpc": "2.0", "id": 3, "method": "tools/call", "params": {"name": "runtime.ping", "arguments": {}}},
            {"jsonrpc": "2.0", "id": 4, "method": "tools/call", "params": {"name": "scene.validate", "arguments": {"path": "testdata/scenes/audit.xml"}}},
        ]
        payload = "\n".join(json.dumps(item) for item in requests) + "\n"
        proc = subprocess.run([sys.executable, str(MCP_DIR / "server.py"), "--root", str(ROOT)], input=payload,
                              capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=120)
        self.assertEqual(proc.returncode, 0, proc.stderr)
        lines = [json.loads(line) for line in proc.stdout.splitlines() if line.strip()]
        self.assertEqual(len(lines), 4)
        self.assertEqual(lines[0]["result"]["serverInfo"]["name"], "absentmotion-mcp")
        self.assertGreaterEqual(len(lines[1]["result"]["tools"]), 150)
        self.assertFalse(lines[2]["result"]["isError"])
        self.assertFalse(lines[3]["result"]["isError"])
        self.assertIn("valid", lines[3]["result"]["structuredContent"])

    def test_http_protocol(self):
        port = 8799
        server = Server(ROOT)
        thread = threading.Thread(target=serve_http, args=(server, "127.0.0.1", port), daemon=True)
        thread.start()
        time.sleep(0.6)
        base = f"http://127.0.0.1:{port}"

        def post(payload):
            request = urllib.request.Request(base + "/mcp", data=json.dumps(payload).encode("utf-8"),
                                             headers={"Content-Type": "application/json", "Accept": "application/json, text/event-stream"})
            with urllib.request.urlopen(request, timeout=30) as response:
                return json.loads(response.read().decode("utf-8")), dict(response.headers)

        init, headers = post({"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {}})
        self.assertIn("Mcp-Session-Id", headers)
        self.assertIn("result", init)
        listed, _ = post({"jsonrpc": "2.0", "id": 2, "method": "tools/list", "params": {}})
        self.assertGreaterEqual(len(listed["result"]["tools"]), 150)
        called, _ = post({"jsonrpc": "2.0", "id": 3, "method": "tools/call", "params": {"name": "runtime.ping", "arguments": {}}})
        self.assertFalse(called["result"]["isError"])
        with urllib.request.urlopen(base + "/health", timeout=10) as response:
            health = json.loads(response.read().decode("utf-8"))
        self.assertEqual(health["status"], "ok")


class InstallContractTest(unittest.TestCase):
    def test_install_configs(self):
        import install
        written = install.write_configs(ROOT)
        paths = {item["path"] for item in written}
        self.assertEqual(paths, {".mcp.json", ".cursor/mcp.json", "opencode.json", ".gemini/settings.json", ".codex/config.toml"})
        report = install.verify(ROOT)
        self.assertTrue(report["ok"], report["problems"])
        self.assertGreaterEqual(report["tools"], 150)


if __name__ == "__main__":
    unittest.main()
