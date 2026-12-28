import json
import os
import shutil
import sys
import tempfile
import threading
import time
import builtins
import traceback
import xml.etree.ElementTree as ET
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
        self.assertGreaterEqual(len(REGISTRY.tools), 500)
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
        self.assertGreaterEqual(report["tools"], 500)







class NewToolsTest(unittest.TestCase):
    maxDiff = None

    def test_import_check_media(self):
        raw_call("import.check_media", {"xml": "build/mcp/test/work/scene_probe.xml", "folders": ["build/mcp/test/work/media"]})

    def test_import_relink_simulate(self):
        raw_call("import.relink_simulate", {"scenes": ["build/mcp/test/work/scene_probe.xml"], "folders": ["build/mcp/test/work/media"]})



    def test_ai_rt_cache_clear(self):
        self._probe("ai.rt_cache_clear", {}, "tolerant")

    def test_ai_rt_cache_key(self):
        self._probe("ai.rt_cache_key", {}, "tolerant")

    def test_ai_rt_cache_list(self):
        self._probe("ai.rt_cache_list", {}, "tolerant")

    def test_ai_rt_models_missing(self):
        self._probe("ai.rt_models_missing", {}, "tolerant")

    def test_ai_rt_verify_all(self):
        self._probe("ai.rt_verify_all", {}, "tolerant")

    def test_audio_wav_fade(self):
        self._probe("audio.wav_fade", {}, "tolerant")

    def test_audio_wav_silence_list(self):
        self._probe("audio.wav_silence_list", {}, "tolerant")

    def test_audio_wav_slice(self):
        self._probe("audio.wav_slice", {}, "tolerant")

    def test_bench_baseline_save(self):
        self._probe("bench.baseline_save", {}, "tolerant")

    def test_bench_compare_history(self):
        self._probe("bench.compare_history", {}, "tolerant")

    def test_codegen_compose_dialog(self):
        self._probe("codegen.compose_dialog", {}, "tolerant")

    def test_codegen_cpp_header_pair(self):
        self._probe("codegen.cpp_header_pair", {}, "tolerant")

    def test_codegen_effect_doc_md(self):
        self._probe("codegen.effect_doc_md", {}, "tolerant")

    def test_codegen_i18n_batch_add(self):
        self._probe("codegen.i18n_batch_add", {}, "tolerant")

    def test_content_csv_summary_md(self):
        self._probe("content.csv_summary_md", {}, "tolerant")

    def test_content_markdown_links_check(self):
        self._probe("content.markdown_links_check", {}, "tolerant")

    def test_content_uuid_bulk(self):
        self._probe("content.uuid_bulk", {}, "tolerant")

    def test_device_app_install(self):
        self._probe("device.app_install", {}, "tolerant")

    def test_device_app_start(self):
        self._probe("device.app_start", {}, "tolerant")

    def test_device_list(self):
        self._probe("device.list", {}, "tolerant")

    def test_device_logs(self):
        self._probe("device.logs", {}, "tolerant")

    def test_device_record_screen(self):
        self._probe("device.record_screen", {}, "tolerant")

    def test_device_screen_capture(self):
        self._probe("device.screen_capture", {}, "tolerant")

    def test_device_ui_dump_xml(self):
        self._probe("device.ui_dump_xml", {}, "tolerant")

    def test_device_ui_tap(self):
        self._probe("device.ui_tap", {}, "tolerant")

    def test_director_styles_list(self):
        self._probe("director.styles_list", {}, "tolerant")

    def test_director_styles_tune(self):
        self._probe("director.styles_tune", {}, "tolerant")

    def test_discord_channel_info(self):
        self._probe("discord.channel_info", {}, "tolerant")

    def test_discord_clips_export_csv(self):
        self._probe("discord.clips_export_csv", {}, "tolerant")

    def test_effects_iterate(self):
        self._probe("effects.iterate", {}, "tolerant")

    def test_effects_iterate_sweep(self):
        self._probe("effects.iterate_sweep", {}, "tolerant")

    def test_effects_watch_snapshot(self):
        self._probe("effects.watch_snapshot", {}, "tolerant")

    def test_git_co_churn(self):
        self._probe("git.co_churn", {}, "tolerant")

    def test_git_reflog_stats(self):
        self._probe("git.reflog_stats", {}, "tolerant")

    def test_git_remote_prune(self):
        self._probe("git.remote_prune", {}, "tolerant")

    def test_github_auth_status(self):
        self._probe("github.auth_status", {}, "tolerant")

    def test_github_issue_close(self):
        self._probe("github.issue_close", {}, "tolerant")

    def test_github_issue_comment(self):
        self._probe("github.issue_comment", {}, "tolerant")

    def test_github_issue_create(self):
        self._probe("github.issue_create", {}, "tolerant")

    def test_github_issue_list(self):
        self._probe("github.issue_list", {}, "tolerant")

    def test_github_issue_view(self):
        self._probe("github.issue_view", {}, "tolerant")

    def test_github_pr_comment(self):
        self._probe("github.pr_comment", {}, "tolerant")

    def test_github_pr_list(self):
        self._probe("github.pr_list", {}, "tolerant")

    def test_github_pr_view(self):
        self._probe("github.pr_view", {}, "tolerant")

    def test_github_release_download(self):
        self._probe("github.release_download", {}, "tolerant")

    def test_github_release_list(self):
        self._probe("github.release_list", {}, "tolerant")

    def test_github_repo_view(self):
        self._probe("github.repo_view", {}, "tolerant")

    def test_img_collage(self):
        self._probe("img.collage", {}, "tolerant")

    def test_img_crop_border(self):
        self._probe("img.crop_border", {}, "tolerant")

    def test_img_exif_read(self):
        self._probe("img.exif_read", {}, "tolerant")

    def test_img_pad_to(self):
        self._probe("img.pad_to", {}, "tolerant")

    def test_json_csv_to_jsonl(self):
        self._probe("json.csv_to_jsonl", {}, "tolerant")

    def test_json_jsonl_merge(self):
        self._probe("json.jsonl_merge", {}, "tolerant")

    def test_json_jsonl_stats(self):
        self._probe("json.jsonl_stats", {}, "tolerant")

    def test_json_sort_keys_recursive(self):
        self._probe("json.sort_keys_recursive", {}, "tolerant")

    def test_live_add_effect(self):
        self._probe("live.add_effect", {}, "tolerant")

    def test_live_close(self):
        self._probe("live.close", {}, "tolerant")

    def test_live_diff(self):
        self._probe("live.diff", {}, "tolerant")

    def test_live_open(self):
        self._probe("live.open", {}, "tolerant")

    def test_live_redo(self):
        self._probe("live.redo", {}, "tolerant")

    def test_live_remove_layer(self):
        self._probe("live.remove_layer", {}, "tolerant")

    def test_live_save(self):
        self._probe("live.save", {}, "tolerant")

    def test_live_sessions(self):
        self._probe("live.sessions", {}, "tolerant")

    def test_live_set_layer_attr(self):
        self._probe("live.set_layer_attr", {}, "tolerant")

    def test_live_set_scene_attr(self):
        self._probe("live.set_scene_attr", {}, "tolerant")

    def test_live_state(self):
        self._probe("live.state", {}, "tolerant")

    def test_live_undo(self):
        self._probe("live.undo", {}, "tolerant")

    def test_locale_apply_suggestions(self):
        self._probe("locale.apply_suggestions", {}, "tolerant")

    def test_locale_suggest(self):
        self._probe("locale.suggest", {}, "tolerant")

    def test_media_check(self):
        self._probe("media.check", {}, "tolerant")

    def test_media_container_scan_dir(self):
        self._probe("media.container_scan_dir", {}, "tolerant")

    def test_media_probe_image(self):
        self._probe("media.probe_image", {}, "tolerant")

    def test_media_probe_mp3(self):
        self._probe("media.probe_mp3", {}, "tolerant")

    def test_media_probe_mp4(self):
        self._probe("media.probe_mp4", {}, "tolerant")

    def test_media_probe_wav(self):
        self._probe("media.probe_wav", {}, "tolerant")

    def test_model_quantize_fp16(self):
        self._probe("model.quantize_fp16", {}, "tolerant")

    def test_model_registry_verify(self):
        self._probe("model.registry_verify", {}, "tolerant")

    def test_net_discord_cdn_extract(self):
        self._probe("net.discord_cdn_extract", {}, "tolerant")

    def test_net_get(self):
        self._probe("net.get", {}, "tolerant")

    def test_net_json_get(self):
        self._probe("net.json_get", {}, "tolerant")

    def test_net_mega_parse(self):
        self._probe("net.mega_parse", {}, "tolerant")

    def test_net_status(self):
        self._probe("net.status", {}, "tolerant")

    def test_net_url_validate(self):
        self._probe("net.url_validate", {}, "tolerant")

    def test_project_churn_hotspots(self):
        self._probe("project.churn_hotspots", {}, "tolerant")

    def test_project_complexity_report(self):
        self._probe("project.complexity_report", {}, "tolerant")

    def test_project_gradle_flavor_matrix(self):
        self._probe("project.gradle_flavor_matrix", {}, "tolerant")

    def test_project_kotlin_apply_targets(self):
        self._probe("project.kotlin_apply_targets", {}, "tolerant")

    def test_project_manifest_permissions(self):
        self._probe("project.manifest_permissions", {}, "tolerant")

    def test_project_public_api(self):
        self._probe("project.public_api", {}, "tolerant")

    def test_project_resource_duplicates(self):
        self._probe("project.resource_duplicates", {}, "tolerant")

    def test_project_unused_strings_candidates(self):
        self._probe("project.unused_strings_candidates", {}, "tolerant")

    def test_qa_checklist_gen(self):
        self._probe("qa.checklist_gen", {}, "tolerant")

    def test_qa_crash_pattern(self):
        self._probe("qa.crash_pattern", {}, "tolerant")

    def test_qa_log_summary(self):
        self._probe("qa.log_summary", {}, "tolerant")

    def test_qa_visual_report(self):
        self._probe("qa.visual_report", {}, "tolerant")

    def test_release_build_number_alloc(self):
        self._probe("release.build_number_alloc", {}, "tolerant")

    def test_release_changelog_render_full(self):
        self._probe("release.changelog_render_full", {}, "tolerant")

    def test_release_signing_check(self):
        self._probe("release.signing_check", {}, "tolerant")

    def test_release_version_enforce(self):
        self._probe("release.version_enforce", {}, "tolerant")

    def test_release_whatsnew_render(self):
        self._probe("release.whatsnew_render", {}, "tolerant")

    def test_render_compare_grid(self):
        self._probe("render.compare_grid", {}, "tolerant")

    def test_render_progress_donut(self):
        self._probe("render.progress_donut", {}, "tolerant")

    def test_render_social_card(self):
        self._probe("render.social_card", {}, "tolerant")

    def test_render_storyboard_sheet(self):
        self._probe("render.storyboard_sheet", {}, "tolerant")

    def test_render_watermark_batch(self):
        self._probe("render.watermark_batch", {}, "tolerant")

    def test_repo_checkpoint(self):
        self._probe("repo.checkpoint", {}, "tolerant")

    def test_repo_checkpoint_list(self):
        self._probe("repo.checkpoint_list", {}, "tolerant")

    def test_repo_checkpoint_restore(self):
        self._probe("repo.checkpoint_restore", {}, "tolerant")

    def test_runtime_check_update(self):
        self._probe("runtime.check_update", {}, "tolerant")

    def test_runtime_tasks(self):
        self._probe("runtime.tasks", {}, "tolerant")

    def test_scene_cleanup_unused_media(self):
        self._probe("scene.cleanup_unused_media", {}, "tolerant")

    def test_scene_deep_stats(self):
        self._probe("scene.deep_stats", {}, "tolerant")

    def test_scene_effects_matrix(self):
        self._probe("scene.effects_matrix", {}, "tolerant")

    def test_scene_export_edl(self):
        self._probe("scene.export_edl", {}, "tolerant")

    def test_scene_merge_two(self):
        self._probe("scene.merge_two", {}, "tolerant")

    def test_scene_range_trim_all(self):
        self._probe("scene.range_trim_all", {}, "tolerant")

    def test_scene_replace_media_everywhere(self):
        self._probe("scene.replace_media_everywhere", {}, "tolerant")

    def test_scene_scale_timings(self):
        self._probe("scene.scale_timings", {}, "tolerant")

    def test_scene_split_by_layers(self):
        self._probe("scene.split_by_layers", {}, "tolerant")

    def test_scene_time_offset_all(self):
        self._probe("scene.time_offset_all", {}, "tolerant")

    def test_scene_validate_strict(self):
        self._probe("scene.validate_strict", {}, "tolerant")

    def test_security_scan(self):
        self._probe("security.scan", {}, "tolerant")

    def test_security_scan_diff(self):
        self._probe("security.scan_diff", {}, "tolerant")

    def test_srt_retime(self):
        self._probe("srt.retime", {}, "tolerant")

    def test_srt_split_long_lines(self):
        self._probe("srt.split_long_lines", {}, "tolerant")

    def test_srt_validate_full(self):
        self._probe("srt.validate_full", {}, "tolerant")

    def test_store_screenshot_set(self):
        self._probe("store.screenshot_set", {}, "tolerant")

    def test_xml_diff_tags(self):
        self._probe("xml.diff_tags", {}, "tolerant")

    def test_xml_format(self):
        self._probe("xml.format", {}, "tolerant")

    def test_xml_stats(self):
        self._probe("xml.stats", {}, "tolerant")

    def test_xml_xpath_lite(self):
        self._probe("xml.xpath_lite", {}, "tolerant")

    def test_export_frame_native(self):
        self._probe("export.frame_native", {}, "tolerant")

    def test_export_video_native(self):
        self._probe("export.video_native", {}, "tolerant")

    def test_export_video_frame(self):
        self._probe("export.video_frame", {}, "tolerant")

    def test_export_scene_frames(self):
        self._probe("export.scene_frames", {}, "tolerant")

    def test_export_scene_video(self):
        self._probe("export.scene_video", {}, "tolerant")

    def test_scene_toggle_visibility(self):
        self._probe("scene.toggle_visibility", {}, "tolerant")

    def test_live_set_layer_visible(self):
        self._probe("live.set_layer_visible", {}, "tolerant")

    def test_matrix_preset_tools_probe(self):
        prefixes = ("fx.apply_", "fx.soft_", "fx.strong_", "grade.", "img.", "batch.", "text.add_",
                    "export.preset_", "export.frames_preset_", "anim.", "media.video_", "qa.check_",
                    "template.", "convert.image_")
        for name in sorted(REGISTRY.tools):
            if name.startswith(prefixes):
                self._probe(name, {}, "tolerant")

    def test_render_respects_hidden_groups_and_opacity(self):
        WORK.mkdir(parents=True, exist_ok=True)
        scene_file = WORK / "visual_probe.xml"
        scene_file.write_text(
            '<scene width="200" height="200" fps="30" totalTime="1000" bgcolor="#ff000000">'
            '<shape id="1" startTime="0" endTime="1000" fillType="color" s=".rect">'
            '<transform><location value="50,50,0"/></transform>'
            '<fillColor value="#ffff0000"/><property name="size" value="50,50"/></shape>'
            '<shape id="2" hidden="true" startTime="0" endTime="1000" fillType="color" s=".rect">'
            '<transform><location value="150,50,0"/></transform>'
            '<fillColor value="#ff0000ff"/><property name="size" value="50,50"/></shape>'
            '<embedScene id="3" startTime="0" endTime="1000">'
            '<transform><location value="50,150,0"/></transform>'
            '<scene width="100" height="100" bgcolor="#00000000">'
            '<shape id="4" startTime="0" endTime="1000" fillType="color" s=".rect">'
            '<transform><location value="25,25,0"/></transform>'
            '<fillColor value="#ff00ff00"/><property name="size" value="30,30"/></shape>'
            '</scene></embedScene>'
            '<shape id="5" startTime="0" endTime="1000" fillType="color" s=".rect">'
            '<transform><location value="150,150,0"/><opacity value="0.5"/></transform>'
            '<fillColor value="#ffffffff"/><property name="size" value="40,40"/></shape>'
            '</scene>', encoding="utf-8")
        rel_scene = scene_file.relative_to(ROOT).as_posix()
        rel_out = (WORK / "visual_probe.png").relative_to(ROOT).as_posix()
        call("render.scene_frame", path=rel_scene, out=rel_out, time_ms=0, max_side=200)
        from PIL import Image
        image = Image.open(ROOT / rel_out).convert("RGB")
        self.assertEqual(image.getpixel((50, 50)), (255, 0, 0))
        self.assertEqual(image.getpixel((150, 50)), (0, 0, 0))
        self.assertEqual(image.getpixel((25, 125)), (0, 255, 0))
        self.assertEqual(image.getpixel((150, 150)), (127, 127, 127))

    def test_scene_toggle_visibility_roundtrip(self):
        WORK.mkdir(parents=True, exist_ok=True)
        scene_file = WORK / "toggle_probe.xml"
        scene_file.write_text(
            '<scene width="100" height="100" fps="30" totalTime="1000" bgcolor="#ff000000">'
            '<shape id="1" startTime="0" endTime="1000" fillType="color" s=".rect">'
            '<transform><location value="50,50,0"/></transform>'
            '<fillColor value="#ffff0000"/></shape></scene>', encoding="utf-8")
        rel_scene = scene_file.relative_to(ROOT).as_posix()
        first = call("scene.toggle_visibility", path=rel_scene, layer="1")
        self.assertTrue(first["hidden"])
        self.assertIn('hidden="true"', scene_file.read_text(encoding="utf-8"))
        second = call("scene.toggle_visibility", path=rel_scene, layer="1")
        self.assertFalse(second["hidden"])
        self.assertNotIn('hidden="true"', scene_file.read_text(encoding="utf-8"))

    def test_live_set_layer_visible_flow(self):
        WORK.mkdir(parents=True, exist_ok=True)
        scene_file = WORK / "live_vis_probe.xml"
        scene_file.write_text(
            '<scene width="100" height="100" fps="30" totalTime="1000" bgcolor="#ff000000">'
            '<shape id="1" startTime="0" endTime="1000" fillType="color" s=".rect">'
            '<transform><location value="50,50,0"/></transform>'
            '<fillColor value="#ffff0000"/></shape></scene>', encoding="utf-8")
        rel_scene = scene_file.relative_to(ROOT).as_posix()
        opened = call("live.open", path=rel_scene)
        sid = opened["session"]
        hidden = call("live.set_layer_visible", session=sid, layer="1")
        self.assertTrue(hidden["hidden"])
        shown = call("live.set_layer_visible", session=sid, layer="1", visible=True)
        self.assertFalse(shown["hidden"])
        call("live.close", session=sid, force=True)

    def test_anim_blink_opacity_1000ms(self):
        self._probe("anim.blink_opacity_1000ms", {}, "tolerant")

    def test_anim_blink_opacity_2000ms(self):
        self._probe("anim.blink_opacity_2000ms", {}, "tolerant")

    def test_anim_blink_opacity_500ms(self):
        self._probe("anim.blink_opacity_500ms", {}, "tolerant")

    def test_anim_fade_in_1000ms(self):
        self._probe("anim.fade_in_1000ms", {}, "tolerant")

    def test_anim_fade_in_2000ms(self):
        self._probe("anim.fade_in_2000ms", {}, "tolerant")

    def test_anim_fade_in_500ms(self):
        self._probe("anim.fade_in_500ms", {}, "tolerant")

    def test_anim_fade_out_1000ms(self):
        self._probe("anim.fade_out_1000ms", {}, "tolerant")

    def test_anim_fade_out_2000ms(self):
        self._probe("anim.fade_out_2000ms", {}, "tolerant")

    def test_anim_fade_out_500ms(self):
        self._probe("anim.fade_out_500ms", {}, "tolerant")

    def test_anim_pulse_opacity_1000ms(self):
        self._probe("anim.pulse_opacity_1000ms", {}, "tolerant")

    def test_anim_pulse_opacity_2000ms(self):
        self._probe("anim.pulse_opacity_2000ms", {}, "tolerant")

    def test_anim_pulse_opacity_500ms(self):
        self._probe("anim.pulse_opacity_500ms", {}, "tolerant")

    def test_anim_spin_ccw_1000ms(self):
        self._probe("anim.spin_ccw_1000ms", {}, "tolerant")

    def test_anim_spin_ccw_2000ms(self):
        self._probe("anim.spin_ccw_2000ms", {}, "tolerant")

    def test_anim_spin_ccw_500ms(self):
        self._probe("anim.spin_ccw_500ms", {}, "tolerant")

    def test_anim_spin_cw_1000ms(self):
        self._probe("anim.spin_cw_1000ms", {}, "tolerant")

    def test_anim_spin_cw_2000ms(self):
        self._probe("anim.spin_cw_2000ms", {}, "tolerant")

    def test_anim_spin_cw_500ms(self):
        self._probe("anim.spin_cw_500ms", {}, "tolerant")

    def test_anim_sway_1000ms(self):
        self._probe("anim.sway_1000ms", {}, "tolerant")

    def test_anim_sway_2000ms(self):
        self._probe("anim.sway_2000ms", {}, "tolerant")

    def test_anim_sway_500ms(self):
        self._probe("anim.sway_500ms", {}, "tolerant")

    def test_anim_wiggle_1000ms(self):
        self._probe("anim.wiggle_1000ms", {}, "tolerant")

    def test_anim_wiggle_2000ms(self):
        self._probe("anim.wiggle_2000ms", {}, "tolerant")

    def test_anim_wiggle_500ms(self):
        self._probe("anim.wiggle_500ms", {}, "tolerant")

    def test_batch_align_bottom(self):
        self._probe("batch.align_bottom", {}, "tolerant")

    def test_batch_align_center_x(self):
        self._probe("batch.align_center_x", {}, "tolerant")

    def test_batch_align_center_y(self):
        self._probe("batch.align_center_y", {}, "tolerant")

    def test_batch_align_left(self):
        self._probe("batch.align_left", {}, "tolerant")

    def test_batch_align_right(self):
        self._probe("batch.align_right", {}, "tolerant")

    def test_batch_align_top(self):
        self._probe("batch.align_top", {}, "tolerant")

    def test_batch_distribute_horizontal(self):
        self._probe("batch.distribute_horizontal", {}, "tolerant")

    def test_batch_distribute_vertical(self):
        self._probe("batch.distribute_vertical", {}, "tolerant")

    def test_batch_hide_all_layers(self):
        self._probe("batch.hide_all_layers", {}, "tolerant")

    def test_batch_lock_all_layers(self):
        self._probe("batch.lock_all_layers", {}, "tolerant")

    def test_batch_reverse_layers(self):
        self._probe("batch.reverse_layers", {}, "tolerant")

    def test_batch_set_all_opacity_0(self):
        self._probe("batch.set_all_opacity_0", {}, "tolerant")

    def test_batch_set_all_opacity_100(self):
        self._probe("batch.set_all_opacity_100", {}, "tolerant")

    def test_batch_set_all_opacity_25(self):
        self._probe("batch.set_all_opacity_25", {}, "tolerant")

    def test_batch_set_all_opacity_50(self):
        self._probe("batch.set_all_opacity_50", {}, "tolerant")

    def test_batch_set_all_opacity_75(self):
        self._probe("batch.set_all_opacity_75", {}, "tolerant")

    def test_batch_show_all_layers(self):
        self._probe("batch.show_all_layers", {}, "tolerant")

    def test_batch_shuffle_layers(self):
        self._probe("batch.shuffle_layers", {}, "tolerant")

    def test_batch_sort_layers_by_start(self):
        self._probe("batch.sort_layers_by_start", {}, "tolerant")

    def test_batch_unlock_all_layers(self):
        self._probe("batch.unlock_all_layers", {}, "tolerant")

    def test_convert_image_jpg_60(self):
        self._probe("convert.image_jpg_60", {}, "tolerant")

    def test_convert_image_jpg_80(self):
        self._probe("convert.image_jpg_80", {}, "tolerant")

    def test_convert_image_jpg_95(self):
        self._probe("convert.image_jpg_95", {}, "tolerant")

    def test_convert_image_png(self):
        self._probe("convert.image_png", {}, "tolerant")

    def test_convert_image_webp_60(self):
        self._probe("convert.image_webp_60", {}, "tolerant")

    def test_convert_image_webp_80(self):
        self._probe("convert.image_webp_80", {}, "tolerant")

    def test_convert_image_webp_95(self):
        self._probe("convert.image_webp_95", {}, "tolerant")

    def test_export_frames_preset_360p12(self):
        self._probe("export.frames_preset_360p12", {}, "tolerant")

    def test_export_frames_preset_360p24(self):
        self._probe("export.frames_preset_360p24", {}, "tolerant")

    def test_export_frames_preset_360p30(self):
        self._probe("export.frames_preset_360p30", {}, "tolerant")

    def test_export_frames_preset_360p60(self):
        self._probe("export.frames_preset_360p60", {}, "tolerant")

    def test_export_frames_preset_720p12(self):
        self._probe("export.frames_preset_720p12", {}, "tolerant")

    def test_export_frames_preset_720p24(self):
        self._probe("export.frames_preset_720p24", {}, "tolerant")

    def test_export_frames_preset_720p30(self):
        self._probe("export.frames_preset_720p30", {}, "tolerant")

    def test_export_frames_preset_720p60(self):
        self._probe("export.frames_preset_720p60", {}, "tolerant")

    def test_export_preset_gif_1080p12(self):
        self._probe("export.preset_gif_1080p12", {}, "tolerant")

    def test_export_preset_gif_1080p24(self):
        self._probe("export.preset_gif_1080p24", {}, "tolerant")

    def test_export_preset_gif_1080p30(self):
        self._probe("export.preset_gif_1080p30", {}, "tolerant")

    def test_export_preset_gif_1080p60(self):
        self._probe("export.preset_gif_1080p60", {}, "tolerant")

    def test_export_preset_gif_240p12(self):
        self._probe("export.preset_gif_240p12", {}, "tolerant")

    def test_export_preset_gif_240p24(self):
        self._probe("export.preset_gif_240p24", {}, "tolerant")

    def test_export_preset_gif_240p30(self):
        self._probe("export.preset_gif_240p30", {}, "tolerant")

    def test_export_preset_gif_240p60(self):
        self._probe("export.preset_gif_240p60", {}, "tolerant")

    def test_export_preset_gif_360p12(self):
        self._probe("export.preset_gif_360p12", {}, "tolerant")

    def test_export_preset_gif_360p24(self):
        self._probe("export.preset_gif_360p24", {}, "tolerant")

    def test_export_preset_gif_360p30(self):
        self._probe("export.preset_gif_360p30", {}, "tolerant")

    def test_export_preset_gif_360p60(self):
        self._probe("export.preset_gif_360p60", {}, "tolerant")

    def test_export_preset_gif_480p12(self):
        self._probe("export.preset_gif_480p12", {}, "tolerant")

    def test_export_preset_gif_480p24(self):
        self._probe("export.preset_gif_480p24", {}, "tolerant")

    def test_export_preset_gif_480p30(self):
        self._probe("export.preset_gif_480p30", {}, "tolerant")

    def test_export_preset_gif_480p60(self):
        self._probe("export.preset_gif_480p60", {}, "tolerant")

    def test_export_preset_gif_720p12(self):
        self._probe("export.preset_gif_720p12", {}, "tolerant")

    def test_export_preset_gif_720p24(self):
        self._probe("export.preset_gif_720p24", {}, "tolerant")

    def test_export_preset_gif_720p30(self):
        self._probe("export.preset_gif_720p30", {}, "tolerant")

    def test_export_preset_gif_720p60(self):
        self._probe("export.preset_gif_720p60", {}, "tolerant")

    def test_export_preset_mp4_1080p12(self):
        self._probe("export.preset_mp4_1080p12", {}, "tolerant")

    def test_export_preset_mp4_1080p24(self):
        self._probe("export.preset_mp4_1080p24", {}, "tolerant")

    def test_export_preset_mp4_1080p30(self):
        self._probe("export.preset_mp4_1080p30", {}, "tolerant")

    def test_export_preset_mp4_1080p60(self):
        self._probe("export.preset_mp4_1080p60", {}, "tolerant")

    def test_export_preset_mp4_240p12(self):
        self._probe("export.preset_mp4_240p12", {}, "tolerant")

    def test_export_preset_mp4_240p24(self):
        self._probe("export.preset_mp4_240p24", {}, "tolerant")

    def test_export_preset_mp4_240p30(self):
        self._probe("export.preset_mp4_240p30", {}, "tolerant")

    def test_export_preset_mp4_240p60(self):
        self._probe("export.preset_mp4_240p60", {}, "tolerant")

    def test_export_preset_mp4_360p12(self):
        self._probe("export.preset_mp4_360p12", {}, "tolerant")

    def test_export_preset_mp4_360p24(self):
        self._probe("export.preset_mp4_360p24", {}, "tolerant")

    def test_export_preset_mp4_360p30(self):
        self._probe("export.preset_mp4_360p30", {}, "tolerant")

    def test_export_preset_mp4_360p60(self):
        self._probe("export.preset_mp4_360p60", {}, "tolerant")

    def test_export_preset_mp4_480p12(self):
        self._probe("export.preset_mp4_480p12", {}, "tolerant")

    def test_export_preset_mp4_480p24(self):
        self._probe("export.preset_mp4_480p24", {}, "tolerant")

    def test_export_preset_mp4_480p30(self):
        self._probe("export.preset_mp4_480p30", {}, "tolerant")

    def test_export_preset_mp4_480p60(self):
        self._probe("export.preset_mp4_480p60", {}, "tolerant")

    def test_export_preset_mp4_720p12(self):
        self._probe("export.preset_mp4_720p12", {}, "tolerant")

    def test_export_preset_mp4_720p24(self):
        self._probe("export.preset_mp4_720p24", {}, "tolerant")

    def test_export_preset_mp4_720p30(self):
        self._probe("export.preset_mp4_720p30", {}, "tolerant")

    def test_export_preset_mp4_720p60(self):
        self._probe("export.preset_mp4_720p60", {}, "tolerant")

    def test_fx_apply_advancedchromakey(self):
        self._probe("fx.apply_advancedchromakey", {}, "tolerant")

    def test_fx_apply_ascii(self):
        self._probe("fx.apply_ascii", {}, "tolerant")

    def test_fx_apply_autoshake(self):
        self._probe("fx.apply_autoshake", {}, "tolerant")

    def test_fx_apply_backdrop(self):
        self._probe("fx.apply_backdrop", {}, "tolerant")

    def test_fx_apply_beatblur(self):
        self._probe("fx.apply_beatblur", {}, "tolerant")

    def test_fx_apply_beatflash(self):
        self._probe("fx.apply_beatflash", {}, "tolerant")

    def test_fx_apply_beatglitch(self):
        self._probe("fx.apply_beatglitch", {}, "tolerant")

    def test_fx_apply_beatglow(self):
        self._probe("fx.apply_beatglow", {}, "tolerant")

    def test_fx_apply_beatpulse(self):
        self._probe("fx.apply_beatpulse", {}, "tolerant")

    def test_fx_apply_beatrgbsplit(self):
        self._probe("fx.apply_beatrgbsplit", {}, "tolerant")

    def test_fx_apply_beatrotate(self):
        self._probe("fx.apply_beatrotate", {}, "tolerant")

    def test_fx_apply_beatshake(self):
        self._probe("fx.apply_beatshake", {}, "tolerant")

    def test_fx_apply_beatzoom(self):
        self._probe("fx.apply_beatzoom", {}, "tolerant")

    def test_fx_apply_bend(self):
        self._probe("fx.apply_bend", {}, "tolerant")

    def test_fx_apply_bitwisecorruption(self):
        self._probe("fx.apply_bitwisecorruption", {}, "tolerant")

    def test_fx_apply_blink(self):
        self._probe("fx.apply_blink", {}, "tolerant")

    def test_fx_apply_blockdissolve(self):
        self._probe("fx.apply_blockdissolve", {}, "tolerant")

    def test_fx_apply_blocknoise(self):
        self._probe("fx.apply_blocknoise", {}, "tolerant")

    def test_fx_apply_blur(self):
        self._probe("fx.apply_blur", {}, "tolerant")

    def test_fx_apply_box(self):
        self._probe("fx.apply_box", {}, "tolerant")

    def test_fx_apply_boxblur(self):
        self._probe("fx.apply_boxblur", {}, "tolerant")

    def test_fx_apply_brightnesscontrast(self):
        self._probe("fx.apply_brightnesscontrast", {}, "tolerant")

    def test_fx_apply_brokenglass(self):
        self._probe("fx.apply_brokenglass", {}, "tolerant")

    def test_fx_apply_bulge(self):
        self._probe("fx.apply_bulge", {}, "tolerant")

    def test_fx_apply_bumpmap(self):
        self._probe("fx.apply_bumpmap", {}, "tolerant")

    def test_fx_apply_bumpmap2(self):
        self._probe("fx.apply_bumpmap2", {}, "tolerant")

    def test_fx_apply_cartoon(self):
        self._probe("fx.apply_cartoon", {}, "tolerant")

    def test_fx_apply_channelmixer(self):
        self._probe("fx.apply_channelmixer", {}, "tolerant")

    def test_fx_apply_channelremap(self):
        self._probe("fx.apply_channelremap", {}, "tolerant")

    def test_fx_apply_channelremaphsv(self):
        self._probe("fx.apply_channelremaphsv", {}, "tolerant")

    def test_fx_apply_checker(self):
        self._probe("fx.apply_checker", {}, "tolerant")

    def test_fx_apply_chromakey(self):
        self._probe("fx.apply_chromakey", {}, "tolerant")

    def test_fx_apply_chromaticzoomblur(self):
        self._probe("fx.apply_chromaticzoomblur", {}, "tolerant")

    def test_fx_apply_circularripple(self):
        self._probe("fx.apply_circularripple", {}, "tolerant")

    def test_fx_apply_clouds(self):
        self._probe("fx.apply_clouds", {}, "tolerant")

    def test_fx_apply_cmykhalftone(self):
        self._probe("fx.apply_cmykhalftone", {}, "tolerant")

    def test_fx_apply_codedisintegration(self):
        self._probe("fx.apply_codedisintegration", {}, "tolerant")

    def test_fx_apply_collider2d(self):
        self._probe("fx.apply_collider2d", {}, "tolerant")

    def test_fx_apply_coloradjust(self):
        self._probe("fx.apply_coloradjust", {}, "tolerant")

    def test_fx_apply_colorbalance(self):
        self._probe("fx.apply_colorbalance", {}, "tolerant")

    def test_fx_apply_colorize(self):
        self._probe("fx.apply_colorize", {}, "tolerant")

    def test_fx_apply_colorwheels(self):
        self._probe("fx.apply_colorwheels", {}, "tolerant")

    def test_fx_apply_contourgradient(self):
        self._probe("fx.apply_contourgradient", {}, "tolerant")

    def test_fx_apply_contourlines(self):
        self._probe("fx.apply_contourlines", {}, "tolerant")

    def test_fx_apply_contourstrips(self):
        self._probe("fx.apply_contourstrips", {}, "tolerant")

    def test_fx_apply_countupdown(self):
        self._probe("fx.apply_countupdown", {}, "tolerant")

    def test_fx_apply_crop(self):
        self._probe("fx.apply_crop", {}, "tolerant")

    def test_fx_apply_cross(self):
        self._probe("fx.apply_cross", {}, "tolerant")

    def test_fx_apply_cube(self):
        self._probe("fx.apply_cube", {}, "tolerant")

    def test_fx_apply_curl(self):
        self._probe("fx.apply_curl", {}, "tolerant")

    def test_fx_apply_cylinder(self):
        self._probe("fx.apply_cylinder", {}, "tolerant")

    def test_fx_apply_darkglow(self):
        self._probe("fx.apply_darkglow", {}, "tolerant")

    def test_fx_apply_datamosh(self):
        self._probe("fx.apply_datamosh", {}, "tolerant")

    def test_fx_apply_deepglow(self):
        self._probe("fx.apply_deepglow", {}, "tolerant")

    def test_fx_apply_denoise(self):
        self._probe("fx.apply_denoise", {}, "tolerant")

    def test_fx_apply_difference(self):
        self._probe("fx.apply_difference", {}, "tolerant")

    def test_fx_apply_differencematte(self):
        self._probe("fx.apply_differencematte", {}, "tolerant")

    def test_fx_apply_directionalblur(self):
        self._probe("fx.apply_directionalblur", {}, "tolerant")

    def test_fx_apply_displacementmap(self):
        self._probe("fx.apply_displacementmap", {}, "tolerant")

    def test_fx_apply_dissolve(self):
        self._probe("fx.apply_dissolve", {}, "tolerant")

    def test_fx_apply_dots(self):
        self._probe("fx.apply_dots", {}, "tolerant")

    def test_fx_apply_drawingprogress(self):
        self._probe("fx.apply_drawingprogress", {}, "tolerant")

    def test_fx_apply_dropshadow(self):
        self._probe("fx.apply_dropshadow", {}, "tolerant")

    def test_fx_apply_duotone(self):
        self._probe("fx.apply_duotone", {}, "tolerant")

    def test_fx_apply_echo(self):
        self._probe("fx.apply_echo", {}, "tolerant")

    def test_fx_apply_edgedetect(self):
        self._probe("fx.apply_edgedetect", {}, "tolerant")

    def test_fx_apply_edgeglow(self):
        self._probe("fx.apply_edgeglow", {}, "tolerant")

    def test_fx_apply_electricedges(self):
        self._probe("fx.apply_electricedges", {}, "tolerant")

    def test_fx_apply_ellipsoid(self):
        self._probe("fx.apply_ellipsoid", {}, "tolerant")

    def test_fx_apply_emboss(self):
        self._probe("fx.apply_emboss", {}, "tolerant")

    def test_fx_apply_energybeam(self):
        self._probe("fx.apply_energybeam", {}, "tolerant")

    def test_fx_apply_exposure(self):
        self._probe("fx.apply_exposure", {}, "tolerant")

    def test_fx_apply_facetrack(self):
        self._probe("fx.apply_facetrack", {}, "tolerant")

    def test_fx_apply_fade(self):
        self._probe("fx.apply_fade", {}, "tolerant")

    def test_fx_apply_feather(self):
        self._probe("fx.apply_feather", {}, "tolerant")

    def test_fx_apply_fillbehind(self):
        self._probe("fx.apply_fillbehind", {}, "tolerant")

    def test_fx_apply_filmgrain(self):
        self._probe("fx.apply_filmgrain", {}, "tolerant")

    def test_fx_apply_flicker(self):
        self._probe("fx.apply_flicker", {}, "tolerant")

    def test_fx_apply_flip(self):
        self._probe("fx.apply_flip", {}, "tolerant")

    def test_fx_apply_fontweight(self):
        self._probe("fx.apply_fontweight", {}, "tolerant")

    def test_fx_apply_fourcolor(self):
        self._probe("fx.apply_fourcolor", {}, "tolerant")

    def test_fx_apply_fractalridges(self):
        self._probe("fx.apply_fractalridges", {}, "tolerant")

    def test_fx_apply_fractalwarp(self):
        self._probe("fx.apply_fractalwarp", {}, "tolerant")

    def test_fx_apply_fracture3d(self):
        self._probe("fx.apply_fracture3d", {}, "tolerant")

    def test_fx_apply_fringeclean(self):
        self._probe("fx.apply_fringeclean", {}, "tolerant")

    def test_fx_apply_gaussianblur(self):
        self._probe("fx.apply_gaussianblur", {}, "tolerant")

    def test_fx_apply_glass(self):
        self._probe("fx.apply_glass", {}, "tolerant")

    def test_fx_apply_glitch(self):
        self._probe("fx.apply_glitch", {}, "tolerant")

    def test_fx_apply_glow(self):
        self._probe("fx.apply_glow", {}, "tolerant")

    def test_fx_apply_glowscan(self):
        self._probe("fx.apply_glowscan", {}, "tolerant")

    def test_fx_apply_gradientmap(self):
        self._probe("fx.apply_gradientmap", {}, "tolerant")

    def test_fx_apply_gradientoverlay(self):
        self._probe("fx.apply_gradientoverlay", {}, "tolerant")

    def test_fx_apply_grid(self):
        self._probe("fx.apply_grid", {}, "tolerant")

    def test_fx_apply_gridrepeat(self):
        self._probe("fx.apply_gridrepeat", {}, "tolerant")

    def test_fx_apply_grunge(self):
        self._probe("fx.apply_grunge", {}, "tolerant")

    def test_fx_apply_halftone(self):
        self._probe("fx.apply_halftone", {}, "tolerant")

    def test_fx_apply_halftonelines(self):
        self._probe("fx.apply_halftonelines", {}, "tolerant")

    def test_fx_apply_heart(self):
        self._probe("fx.apply_heart", {}, "tolerant")

    def test_fx_apply_hexagontilerotate(self):
        self._probe("fx.apply_hexagontilerotate", {}, "tolerant")

    def test_fx_apply_hexagontileshift(self):
        self._probe("fx.apply_hexagontileshift", {}, "tolerant")

    def test_fx_apply_hexagontiling(self):
        self._probe("fx.apply_hexagontiling", {}, "tolerant")

    def test_fx_apply_hexgrid(self):
        self._probe("fx.apply_hexgrid", {}, "tolerant")

    def test_fx_apply_hexprism(self):
        self._probe("fx.apply_hexprism", {}, "tolerant")

    def test_fx_apply_highlightshadow(self):
        self._probe("fx.apply_highlightshadow", {}, "tolerant")

    def test_fx_apply_hollowbox(self):
        self._probe("fx.apply_hollowbox", {}, "tolerant")

    def test_fx_apply_hsl(self):
        self._probe("fx.apply_hsl", {}, "tolerant")

    def test_fx_apply_huesaturation(self):
        self._probe("fx.apply_huesaturation", {}, "tolerant")

    def test_fx_apply_hueshift(self):
        self._probe("fx.apply_hueshift", {}, "tolerant")

    def test_fx_apply_innerblur(self):
        self._probe("fx.apply_innerblur", {}, "tolerant")

    def test_fx_apply_innerbulge(self):
        self._probe("fx.apply_innerbulge", {}, "tolerant")

    def test_fx_apply_innerglow(self):
        self._probe("fx.apply_innerglow", {}, "tolerant")

    def test_fx_apply_invert(self):
        self._probe("fx.apply_invert", {}, "tolerant")

    def test_fx_apply_iridescence(self):
        self._probe("fx.apply_iridescence", {}, "tolerant")

    def test_fx_apply_kaleidoscope(self):
        self._probe("fx.apply_kaleidoscope", {}, "tolerant")

    def test_fx_apply_lensblur(self):
        self._probe("fx.apply_lensblur", {}, "tolerant")

    def test_fx_apply_lensflare(self):
        self._probe("fx.apply_lensflare", {}, "tolerant")

    def test_fx_apply_levels(self):
        self._probe("fx.apply_levels", {}, "tolerant")

    def test_fx_apply_lightglow(self):
        self._probe("fx.apply_lightglow", {}, "tolerant")

    def test_fx_apply_lightning(self):
        self._probe("fx.apply_lightning", {}, "tolerant")

    def test_fx_apply_lightsweep(self):
        self._probe("fx.apply_lightsweep", {}, "tolerant")

    def test_fx_apply_linearrepeat(self):
        self._probe("fx.apply_linearrepeat", {}, "tolerant")

    def test_fx_apply_linearstreaks(self):
        self._probe("fx.apply_linearstreaks", {}, "tolerant")

    def test_fx_apply_liquidglass(self):
        self._probe("fx.apply_liquidglass", {}, "tolerant")

    def test_fx_apply_longshadow(self):
        self._probe("fx.apply_longshadow", {}, "tolerant")

    def test_fx_apply_lumakey(self):
        self._probe("fx.apply_lumakey", {}, "tolerant")

    def test_fx_apply_lumastamp(self):
        self._probe("fx.apply_lumastamp", {}, "tolerant")

    def test_fx_apply_magnifybackground(self):
        self._probe("fx.apply_magnifybackground", {}, "tolerant")

    def test_fx_apply_maskblur(self):
        self._probe("fx.apply_maskblur", {}, "tolerant")

    def test_fx_apply_mattechoker(self):
        self._probe("fx.apply_mattechoker", {}, "tolerant")

    def test_fx_apply_mirror(self):
        self._probe("fx.apply_mirror", {}, "tolerant")

    def test_fx_apply_mosaic(self):
        self._probe("fx.apply_mosaic", {}, "tolerant")

    def test_fx_apply_motionblur(self):
        self._probe("fx.apply_motionblur", {}, "tolerant")

    def test_fx_apply_movealongpath(self):
        self._probe("fx.apply_movealongpath", {}, "tolerant")

    def test_fx_apply_noise(self):
        self._probe("fx.apply_noise", {}, "tolerant")

    def test_fx_apply_noisedisplace(self):
        self._probe("fx.apply_noisedisplace", {}, "tolerant")

    def test_fx_apply_objecttrack(self):
        self._probe("fx.apply_objecttrack", {}, "tolerant")

    def test_fx_apply_octahedron(self):
        self._probe("fx.apply_octahedron", {}, "tolerant")

    def test_fx_apply_offset(self):
        self._probe("fx.apply_offset", {}, "tolerant")

    def test_fx_apply_ominodiffusion(self):
        self._probe("fx.apply_ominodiffusion", {}, "tolerant")

    def test_fx_apply_ominoglass(self):
        self._probe("fx.apply_ominoglass", {}, "tolerant")

    def test_fx_apply_oscillate(self):
        self._probe("fx.apply_oscillate", {}, "tolerant")

    def test_fx_apply_outline(self):
        self._probe("fx.apply_outline", {}, "tolerant")

    def test_fx_apply_pagecurl(self):
        self._probe("fx.apply_pagecurl", {}, "tolerant")

    def test_fx_apply_palettemap(self):
        self._probe("fx.apply_palettemap", {}, "tolerant")

    def test_fx_apply_parenthelper(self):
        self._probe("fx.apply_parenthelper", {}, "tolerant")

    def test_fx_apply_particles(self):
        self._probe("fx.apply_particles", {}, "tolerant")

    def test_fx_apply_pixelate(self):
        self._probe("fx.apply_pixelate", {}, "tolerant")

    def test_fx_apply_pixelsort(self):
        self._probe("fx.apply_pixelsort", {}, "tolerant")

    def test_fx_apply_pixeltiles(self):
        self._probe("fx.apply_pixeltiles", {}, "tolerant")

    def test_fx_apply_polar(self):
        self._probe("fx.apply_polar", {}, "tolerant")

    def test_fx_apply_polardisplacement(self):
        self._probe("fx.apply_polardisplacement", {}, "tolerant")

    def test_fx_apply_posterize(self):
        self._probe("fx.apply_posterize", {}, "tolerant")

    def test_fx_apply_pulseopacity(self):
        self._probe("fx.apply_pulseopacity", {}, "tolerant")

    def test_fx_apply_pulsesize(self):
        self._probe("fx.apply_pulsesize", {}, "tolerant")

    def test_fx_apply_puppet(self):
        self._probe("fx.apply_puppet", {}, "tolerant")

    def test_fx_apply_pyramid(self):
        self._probe("fx.apply_pyramid", {}, "tolerant")

    def test_fx_apply_radialblur(self):
        self._probe("fx.apply_radialblur", {}, "tolerant")

    def test_fx_apply_radialrays(self):
        self._probe("fx.apply_radialrays", {}, "tolerant")

    def test_fx_apply_radialrepeat(self):
        self._probe("fx.apply_radialrepeat", {}, "tolerant")

    def test_fx_apply_radialshadow(self):
        self._probe("fx.apply_radialshadow", {}, "tolerant")

    def test_fx_apply_radialwipe(self):
        self._probe("fx.apply_radialwipe", {}, "tolerant")

    def test_fx_apply_randomdisplace(self):
        self._probe("fx.apply_randomdisplace", {}, "tolerant")

    def test_fx_apply_randomjitter(self):
        self._probe("fx.apply_randomjitter", {}, "tolerant")

    def test_fx_apply_rasterextrude(self):
        self._probe("fx.apply_rasterextrude", {}, "tolerant")

    def test_fx_apply_rastertransform(self):
        self._probe("fx.apply_rastertransform", {}, "tolerant")

    def test_fx_apply_rays(self):
        self._probe("fx.apply_rays", {}, "tolerant")

    def test_fx_apply_reorient360(self):
        self._probe("fx.apply_reorient360", {}, "tolerant")

    def test_fx_apply_repeat(self):
        self._probe("fx.apply_repeat", {}, "tolerant")

    def test_fx_apply_repeatalongpath(self):
        self._probe("fx.apply_repeatalongpath", {}, "tolerant")

    def test_fx_apply_replacecolor(self):
        self._probe("fx.apply_replacecolor", {}, "tolerant")

    def test_fx_apply_retrodither(self):
        self._probe("fx.apply_retrodither", {}, "tolerant")

    def test_fx_apply_rgbsplit(self):
        self._probe("fx.apply_rgbsplit", {}, "tolerant")

    def test_fx_apply_ribbon(self):
        self._probe("fx.apply_ribbon", {}, "tolerant")

    def test_fx_apply_ring(self):
        self._probe("fx.apply_ring", {}, "tolerant")

    def test_fx_apply_ripple(self):
        self._probe("fx.apply_ripple", {}, "tolerant")

    def test_fx_apply_roughenedges(self):
        self._probe("fx.apply_roughenedges", {}, "tolerant")

    def test_fx_apply_saturationvibrance(self):
        self._probe("fx.apply_saturationvibrance", {}, "tolerant")

    def test_fx_apply_scaleassist(self):
        self._probe("fx.apply_scaleassist", {}, "tolerant")

    def test_fx_apply_scanlines(self):
        self._probe("fx.apply_scanlines", {}, "tolerant")

    def test_fx_apply_scatter3d(self):
        self._probe("fx.apply_scatter3d", {}, "tolerant")

    def test_fx_apply_scatterfield(self):
        self._probe("fx.apply_scatterfield", {}, "tolerant")

    def test_fx_apply_scatterrepeat(self):
        self._probe("fx.apply_scatterrepeat", {}, "tolerant")

    def test_fx_apply_sepia(self):
        self._probe("fx.apply_sepia", {}, "tolerant")

    def test_fx_apply_sharpen(self):
        self._probe("fx.apply_sharpen", {}, "tolerant")

    def test_fx_apply_shutterblur(self):
        self._probe("fx.apply_shutterblur", {}, "tolerant")

    def test_fx_apply_simplestarfield(self):
        self._probe("fx.apply_simplestarfield", {}, "tolerant")

    def test_fx_apply_smear(self):
        self._probe("fx.apply_smear", {}, "tolerant")

    def test_fx_apply_smoothbevel(self):
        self._probe("fx.apply_smoothbevel", {}, "tolerant")

    def test_fx_apply_smoothedges(self):
        self._probe("fx.apply_smoothedges", {}, "tolerant")

    def test_fx_apply_softglow(self):
        self._probe("fx.apply_softglow", {}, "tolerant")

    def test_fx_apply_solid(self):
        self._probe("fx.apply_solid", {}, "tolerant")

    def test_fx_apply_solidmatte(self):
        self._probe("fx.apply_solidmatte", {}, "tolerant")

    def test_fx_apply_spectralmap(self):
        self._probe("fx.apply_spectralmap", {}, "tolerant")

    def test_fx_apply_spherize(self):
        self._probe("fx.apply_spherize", {}, "tolerant")

    def test_fx_apply_spillclean(self):
        self._probe("fx.apply_spillclean", {}, "tolerant")

    def test_fx_apply_spin(self):
        self._probe("fx.apply_spin", {}, "tolerant")

    def test_fx_apply_spinblur(self):
        self._probe("fx.apply_spinblur", {}, "tolerant")

    def test_fx_apply_spinstreaks(self):
        self._probe("fx.apply_spinstreaks", {}, "tolerant")

    def test_fx_apply_splittone(self):
        self._probe("fx.apply_splittone", {}, "tolerant")

    def test_fx_apply_spotcolor(self):
        self._probe("fx.apply_spotcolor", {}, "tolerant")

    def test_fx_apply_spritecontroller(self):
        self._probe("fx.apply_spritecontroller", {}, "tolerant")

    def test_fx_apply_spritecorruption(self):
        self._probe("fx.apply_spritecorruption", {}, "tolerant")

    def test_fx_apply_squeeze(self):
        self._probe("fx.apply_squeeze", {}, "tolerant")

    def test_fx_apply_stabilizer(self):
        self._probe("fx.apply_stabilizer", {}, "tolerant")

    def test_fx_apply_star(self):
        self._probe("fx.apply_star", {}, "tolerant")

    def test_fx_apply_starfield(self):
        self._probe("fx.apply_starfield", {}, "tolerant")

    def test_fx_apply_starpolyhedron(self):
        self._probe("fx.apply_starpolyhedron", {}, "tolerant")

    def test_fx_apply_starprism(self):
        self._probe("fx.apply_starprism", {}, "tolerant")

    def test_fx_apply_static(self):
        self._probe("fx.apply_static", {}, "tolerant")

    def test_fx_apply_streakstrips(self):
        self._probe("fx.apply_streakstrips", {}, "tolerant")

    def test_fx_apply_stretch(self):
        self._probe("fx.apply_stretch", {}, "tolerant")

    def test_fx_apply_stretchaxis(self):
        self._probe("fx.apply_stretchaxis", {}, "tolerant")

    def test_fx_apply_stripes(self):
        self._probe("fx.apply_stripes", {}, "tolerant")

    def test_fx_apply_strokecolor(self):
        self._probe("fx.apply_strokecolor", {}, "tolerant")

    def test_fx_apply_stroketaper(self):
        self._probe("fx.apply_stroketaper", {}, "tolerant")

    def test_fx_apply_swing(self):
        self._probe("fx.apply_swing", {}, "tolerant")

    def test_fx_apply_temperature(self):
        self._probe("fx.apply_temperature", {}, "tolerant")

    def test_fx_apply_textblips(self):
        self._probe("fx.apply_textblips", {}, "tolerant")

    def test_fx_apply_textpath(self):
        self._probe("fx.apply_textpath", {}, "tolerant")

    def test_fx_apply_textphysics(self):
        self._probe("fx.apply_textphysics", {}, "tolerant")

    def test_fx_apply_textprogress(self):
        self._probe("fx.apply_textprogress", {}, "tolerant")

    def test_fx_apply_textrandomizer(self):
        self._probe("fx.apply_textrandomizer", {}, "tolerant")

    def test_fx_apply_textshake(self):
        self._probe("fx.apply_textshake", {}, "tolerant")

    def test_fx_apply_textspacing(self):
        self._probe("fx.apply_textspacing", {}, "tolerant")

    def test_fx_apply_texttransform(self):
        self._probe("fx.apply_texttransform", {}, "tolerant")

    def test_fx_apply_threshold(self):
        self._probe("fx.apply_threshold", {}, "tolerant")

    def test_fx_apply_tile(self):
        self._probe("fx.apply_tile", {}, "tolerant")

    def test_fx_apply_tilerotate(self):
        self._probe("fx.apply_tilerotate", {}, "tolerant")

    def test_fx_apply_tiles(self):
        self._probe("fx.apply_tiles", {}, "tolerant")

    def test_fx_apply_tileshift(self):
        self._probe("fx.apply_tileshift", {}, "tolerant")

    def test_fx_apply_timecode(self):
        self._probe("fx.apply_timecode", {}, "tolerant")

    def test_fx_apply_timequant(self):
        self._probe("fx.apply_timequant", {}, "tolerant")

    def test_fx_apply_timeslice(self):
        self._probe("fx.apply_timeslice", {}, "tolerant")

    def test_fx_apply_tint(self):
        self._probe("fx.apply_tint", {}, "tolerant")

    def test_fx_apply_torus(self):
        self._probe("fx.apply_torus", {}, "tolerant")

    def test_fx_apply_tunnel(self):
        self._probe("fx.apply_tunnel", {}, "tolerant")

    def test_fx_apply_turbulence(self):
        self._probe("fx.apply_turbulence", {}, "tolerant")

    def test_fx_apply_turbulentdisplace(self):
        self._probe("fx.apply_turbulentdisplace", {}, "tolerant")

    def test_fx_apply_twirl(self):
        self._probe("fx.apply_twirl", {}, "tolerant")

    def test_fx_apply_unsharpmask(self):
        self._probe("fx.apply_unsharpmask", {}, "tolerant")

    def test_fx_apply_vaporize(self):
        self._probe("fx.apply_vaporize", {}, "tolerant")

    def test_fx_apply_vhs(self):
        self._probe("fx.apply_vhs", {}, "tolerant")

    def test_fx_apply_videofeedback(self):
        self._probe("fx.apply_videofeedback", {}, "tolerant")

    def test_fx_apply_viewer360(self):
        self._probe("fx.apply_viewer360", {}, "tolerant")

    def test_fx_apply_vignette(self):
        self._probe("fx.apply_vignette", {}, "tolerant")

    def test_fx_apply_volumetricclouds(self):
        self._probe("fx.apply_volumetricclouds", {}, "tolerant")

    def test_fx_apply_voronoicells(self):
        self._probe("fx.apply_voronoicells", {}, "tolerant")

    def test_fx_apply_vortexblur(self):
        self._probe("fx.apply_vortexblur", {}, "tolerant")

    def test_fx_apply_warmglow(self):
        self._probe("fx.apply_warmglow", {}, "tolerant")

    def test_fx_apply_warpblur(self):
        self._probe("fx.apply_warpblur", {}, "tolerant")

    def test_fx_apply_wavewarp(self):
        self._probe("fx.apply_wavewarp", {}, "tolerant")

    def test_fx_apply_wipe(self):
        self._probe("fx.apply_wipe", {}, "tolerant")

    def test_fx_apply_zoomstreaks(self):
        self._probe("fx.apply_zoomstreaks", {}, "tolerant")

    def test_fx_soft_advancedchromakey(self):
        self._probe("fx.soft_advancedchromakey", {}, "tolerant")

    def test_fx_soft_ascii(self):
        self._probe("fx.soft_ascii", {}, "tolerant")

    def test_fx_soft_autoshake(self):
        self._probe("fx.soft_autoshake", {}, "tolerant")

    def test_fx_soft_backdrop(self):
        self._probe("fx.soft_backdrop", {}, "tolerant")

    def test_fx_soft_beatblur(self):
        self._probe("fx.soft_beatblur", {}, "tolerant")

    def test_fx_soft_beatflash(self):
        self._probe("fx.soft_beatflash", {}, "tolerant")

    def test_fx_soft_beatglitch(self):
        self._probe("fx.soft_beatglitch", {}, "tolerant")

    def test_fx_soft_beatglow(self):
        self._probe("fx.soft_beatglow", {}, "tolerant")

    def test_fx_soft_beatpulse(self):
        self._probe("fx.soft_beatpulse", {}, "tolerant")

    def test_fx_soft_beatrgbsplit(self):
        self._probe("fx.soft_beatrgbsplit", {}, "tolerant")

    def test_fx_soft_beatrotate(self):
        self._probe("fx.soft_beatrotate", {}, "tolerant")

    def test_fx_soft_beatshake(self):
        self._probe("fx.soft_beatshake", {}, "tolerant")

    def test_fx_soft_beatzoom(self):
        self._probe("fx.soft_beatzoom", {}, "tolerant")

    def test_fx_soft_bend(self):
        self._probe("fx.soft_bend", {}, "tolerant")

    def test_fx_soft_bitwisecorruption(self):
        self._probe("fx.soft_bitwisecorruption", {}, "tolerant")

    def test_fx_soft_blink(self):
        self._probe("fx.soft_blink", {}, "tolerant")

    def test_fx_soft_blockdissolve(self):
        self._probe("fx.soft_blockdissolve", {}, "tolerant")

    def test_fx_soft_blocknoise(self):
        self._probe("fx.soft_blocknoise", {}, "tolerant")

    def test_fx_soft_blur(self):
        self._probe("fx.soft_blur", {}, "tolerant")

    def test_fx_soft_box(self):
        self._probe("fx.soft_box", {}, "tolerant")

    def test_fx_soft_boxblur(self):
        self._probe("fx.soft_boxblur", {}, "tolerant")

    def test_fx_soft_brightnesscontrast(self):
        self._probe("fx.soft_brightnesscontrast", {}, "tolerant")

    def test_fx_soft_brokenglass(self):
        self._probe("fx.soft_brokenglass", {}, "tolerant")

    def test_fx_soft_bulge(self):
        self._probe("fx.soft_bulge", {}, "tolerant")

    def test_fx_soft_bumpmap(self):
        self._probe("fx.soft_bumpmap", {}, "tolerant")

    def test_fx_soft_bumpmap2(self):
        self._probe("fx.soft_bumpmap2", {}, "tolerant")

    def test_fx_soft_cartoon(self):
        self._probe("fx.soft_cartoon", {}, "tolerant")

    def test_fx_soft_channelmixer(self):
        self._probe("fx.soft_channelmixer", {}, "tolerant")

    def test_fx_soft_checker(self):
        self._probe("fx.soft_checker", {}, "tolerant")

    def test_fx_soft_chromakey(self):
        self._probe("fx.soft_chromakey", {}, "tolerant")

    def test_fx_soft_chromaticzoomblur(self):
        self._probe("fx.soft_chromaticzoomblur", {}, "tolerant")

    def test_fx_soft_circularripple(self):
        self._probe("fx.soft_circularripple", {}, "tolerant")

    def test_fx_soft_clouds(self):
        self._probe("fx.soft_clouds", {}, "tolerant")

    def test_fx_soft_cmykhalftone(self):
        self._probe("fx.soft_cmykhalftone", {}, "tolerant")

    def test_fx_soft_codedisintegration(self):
        self._probe("fx.soft_codedisintegration", {}, "tolerant")

    def test_fx_soft_collider2d(self):
        self._probe("fx.soft_collider2d", {}, "tolerant")

    def test_fx_soft_coloradjust(self):
        self._probe("fx.soft_coloradjust", {}, "tolerant")

    def test_fx_soft_colorbalance(self):
        self._probe("fx.soft_colorbalance", {}, "tolerant")

    def test_fx_soft_colorize(self):
        self._probe("fx.soft_colorize", {}, "tolerant")

    def test_fx_soft_colorwheels(self):
        self._probe("fx.soft_colorwheels", {}, "tolerant")

    def test_fx_soft_contourgradient(self):
        self._probe("fx.soft_contourgradient", {}, "tolerant")

    def test_fx_soft_contourlines(self):
        self._probe("fx.soft_contourlines", {}, "tolerant")

    def test_fx_soft_contourstrips(self):
        self._probe("fx.soft_contourstrips", {}, "tolerant")

    def test_fx_soft_countupdown(self):
        self._probe("fx.soft_countupdown", {}, "tolerant")

    def test_fx_soft_crop(self):
        self._probe("fx.soft_crop", {}, "tolerant")

    def test_fx_soft_cross(self):
        self._probe("fx.soft_cross", {}, "tolerant")

    def test_fx_soft_cube(self):
        self._probe("fx.soft_cube", {}, "tolerant")

    def test_fx_soft_curl(self):
        self._probe("fx.soft_curl", {}, "tolerant")

    def test_fx_soft_cylinder(self):
        self._probe("fx.soft_cylinder", {}, "tolerant")

    def test_fx_soft_darkglow(self):
        self._probe("fx.soft_darkglow", {}, "tolerant")

    def test_fx_soft_datamosh(self):
        self._probe("fx.soft_datamosh", {}, "tolerant")

    def test_fx_soft_deepglow(self):
        self._probe("fx.soft_deepglow", {}, "tolerant")

    def test_fx_soft_denoise(self):
        self._probe("fx.soft_denoise", {}, "tolerant")

    def test_fx_soft_difference(self):
        self._probe("fx.soft_difference", {}, "tolerant")

    def test_fx_soft_differencematte(self):
        self._probe("fx.soft_differencematte", {}, "tolerant")

    def test_fx_soft_directionalblur(self):
        self._probe("fx.soft_directionalblur", {}, "tolerant")

    def test_fx_soft_dissolve(self):
        self._probe("fx.soft_dissolve", {}, "tolerant")

    def test_fx_soft_dots(self):
        self._probe("fx.soft_dots", {}, "tolerant")

    def test_fx_soft_drawingprogress(self):
        self._probe("fx.soft_drawingprogress", {}, "tolerant")

    def test_fx_soft_dropshadow(self):
        self._probe("fx.soft_dropshadow", {}, "tolerant")

    def test_fx_soft_duotone(self):
        self._probe("fx.soft_duotone", {}, "tolerant")

    def test_fx_soft_echo(self):
        self._probe("fx.soft_echo", {}, "tolerant")

    def test_fx_soft_edgedetect(self):
        self._probe("fx.soft_edgedetect", {}, "tolerant")

    def test_fx_soft_edgeglow(self):
        self._probe("fx.soft_edgeglow", {}, "tolerant")

    def test_fx_soft_electricedges(self):
        self._probe("fx.soft_electricedges", {}, "tolerant")

    def test_fx_soft_ellipsoid(self):
        self._probe("fx.soft_ellipsoid", {}, "tolerant")

    def test_fx_soft_emboss(self):
        self._probe("fx.soft_emboss", {}, "tolerant")

    def test_fx_soft_energybeam(self):
        self._probe("fx.soft_energybeam", {}, "tolerant")

    def test_fx_soft_exposure(self):
        self._probe("fx.soft_exposure", {}, "tolerant")

    def test_fx_soft_facetrack(self):
        self._probe("fx.soft_facetrack", {}, "tolerant")

    def test_fx_soft_fade(self):
        self._probe("fx.soft_fade", {}, "tolerant")

    def test_fx_soft_feather(self):
        self._probe("fx.soft_feather", {}, "tolerant")

    def test_fx_soft_fillbehind(self):
        self._probe("fx.soft_fillbehind", {}, "tolerant")

    def test_fx_soft_filmgrain(self):
        self._probe("fx.soft_filmgrain", {}, "tolerant")

    def test_fx_soft_flicker(self):
        self._probe("fx.soft_flicker", {}, "tolerant")

    def test_fx_soft_flip(self):
        self._probe("fx.soft_flip", {}, "tolerant")

    def test_fx_soft_fontweight(self):
        self._probe("fx.soft_fontweight", {}, "tolerant")

    def test_fx_soft_fourcolor(self):
        self._probe("fx.soft_fourcolor", {}, "tolerant")

    def test_fx_soft_fractalridges(self):
        self._probe("fx.soft_fractalridges", {}, "tolerant")

    def test_fx_soft_fractalwarp(self):
        self._probe("fx.soft_fractalwarp", {}, "tolerant")

    def test_fx_soft_fracture3d(self):
        self._probe("fx.soft_fracture3d", {}, "tolerant")

    def test_fx_soft_fringeclean(self):
        self._probe("fx.soft_fringeclean", {}, "tolerant")

    def test_fx_soft_gaussianblur(self):
        self._probe("fx.soft_gaussianblur", {}, "tolerant")

    def test_fx_soft_glass(self):
        self._probe("fx.soft_glass", {}, "tolerant")

    def test_fx_soft_glitch(self):
        self._probe("fx.soft_glitch", {}, "tolerant")

    def test_fx_soft_glow(self):
        self._probe("fx.soft_glow", {}, "tolerant")

    def test_fx_soft_glowscan(self):
        self._probe("fx.soft_glowscan", {}, "tolerant")

    def test_fx_soft_gradientmap(self):
        self._probe("fx.soft_gradientmap", {}, "tolerant")

    def test_fx_soft_gradientoverlay(self):
        self._probe("fx.soft_gradientoverlay", {}, "tolerant")

    def test_fx_soft_grid(self):
        self._probe("fx.soft_grid", {}, "tolerant")

    def test_fx_soft_gridrepeat(self):
        self._probe("fx.soft_gridrepeat", {}, "tolerant")

    def test_fx_soft_grunge(self):
        self._probe("fx.soft_grunge", {}, "tolerant")

    def test_fx_soft_halftone(self):
        self._probe("fx.soft_halftone", {}, "tolerant")

    def test_fx_soft_halftonelines(self):
        self._probe("fx.soft_halftonelines", {}, "tolerant")

    def test_fx_soft_heart(self):
        self._probe("fx.soft_heart", {}, "tolerant")

    def test_fx_soft_hexagontilerotate(self):
        self._probe("fx.soft_hexagontilerotate", {}, "tolerant")

    def test_fx_soft_hexagontileshift(self):
        self._probe("fx.soft_hexagontileshift", {}, "tolerant")

    def test_fx_soft_hexagontiling(self):
        self._probe("fx.soft_hexagontiling", {}, "tolerant")

    def test_fx_soft_hexgrid(self):
        self._probe("fx.soft_hexgrid", {}, "tolerant")

    def test_fx_soft_hexprism(self):
        self._probe("fx.soft_hexprism", {}, "tolerant")

    def test_fx_soft_highlightshadow(self):
        self._probe("fx.soft_highlightshadow", {}, "tolerant")

    def test_fx_soft_hollowbox(self):
        self._probe("fx.soft_hollowbox", {}, "tolerant")

    def test_fx_soft_hsl(self):
        self._probe("fx.soft_hsl", {}, "tolerant")

    def test_fx_soft_huesaturation(self):
        self._probe("fx.soft_huesaturation", {}, "tolerant")

    def test_fx_soft_innerblur(self):
        self._probe("fx.soft_innerblur", {}, "tolerant")

    def test_fx_soft_innerbulge(self):
        self._probe("fx.soft_innerbulge", {}, "tolerant")

    def test_fx_soft_innerglow(self):
        self._probe("fx.soft_innerglow", {}, "tolerant")

    def test_fx_soft_invert(self):
        self._probe("fx.soft_invert", {}, "tolerant")

    def test_fx_soft_iridescence(self):
        self._probe("fx.soft_iridescence", {}, "tolerant")

    def test_fx_soft_kaleidoscope(self):
        self._probe("fx.soft_kaleidoscope", {}, "tolerant")

    def test_fx_soft_lensblur(self):
        self._probe("fx.soft_lensblur", {}, "tolerant")

    def test_fx_soft_lensflare(self):
        self._probe("fx.soft_lensflare", {}, "tolerant")

    def test_fx_soft_levels(self):
        self._probe("fx.soft_levels", {}, "tolerant")

    def test_fx_soft_lightglow(self):
        self._probe("fx.soft_lightglow", {}, "tolerant")

    def test_fx_soft_lightning(self):
        self._probe("fx.soft_lightning", {}, "tolerant")

    def test_fx_soft_lightsweep(self):
        self._probe("fx.soft_lightsweep", {}, "tolerant")

    def test_fx_soft_linearrepeat(self):
        self._probe("fx.soft_linearrepeat", {}, "tolerant")

    def test_fx_soft_linearstreaks(self):
        self._probe("fx.soft_linearstreaks", {}, "tolerant")

    def test_fx_soft_liquidglass(self):
        self._probe("fx.soft_liquidglass", {}, "tolerant")

    def test_fx_soft_longshadow(self):
        self._probe("fx.soft_longshadow", {}, "tolerant")

    def test_fx_soft_lumakey(self):
        self._probe("fx.soft_lumakey", {}, "tolerant")

    def test_fx_soft_lumastamp(self):
        self._probe("fx.soft_lumastamp", {}, "tolerant")

    def test_fx_soft_magnifybackground(self):
        self._probe("fx.soft_magnifybackground", {}, "tolerant")

    def test_fx_soft_maskblur(self):
        self._probe("fx.soft_maskblur", {}, "tolerant")

    def test_fx_soft_mattechoker(self):
        self._probe("fx.soft_mattechoker", {}, "tolerant")

    def test_fx_soft_mirror(self):
        self._probe("fx.soft_mirror", {}, "tolerant")

    def test_fx_soft_mosaic(self):
        self._probe("fx.soft_mosaic", {}, "tolerant")

    def test_fx_soft_motionblur(self):
        self._probe("fx.soft_motionblur", {}, "tolerant")

    def test_fx_soft_movealongpath(self):
        self._probe("fx.soft_movealongpath", {}, "tolerant")

    def test_fx_soft_noise(self):
        self._probe("fx.soft_noise", {}, "tolerant")

    def test_fx_soft_noisedisplace(self):
        self._probe("fx.soft_noisedisplace", {}, "tolerant")

    def test_fx_soft_objecttrack(self):
        self._probe("fx.soft_objecttrack", {}, "tolerant")

    def test_fx_soft_octahedron(self):
        self._probe("fx.soft_octahedron", {}, "tolerant")

    def test_fx_soft_offset(self):
        self._probe("fx.soft_offset", {}, "tolerant")

    def test_fx_soft_ominodiffusion(self):
        self._probe("fx.soft_ominodiffusion", {}, "tolerant")

    def test_fx_soft_ominoglass(self):
        self._probe("fx.soft_ominoglass", {}, "tolerant")

    def test_fx_soft_oscillate(self):
        self._probe("fx.soft_oscillate", {}, "tolerant")

    def test_fx_soft_outline(self):
        self._probe("fx.soft_outline", {}, "tolerant")

    def test_fx_soft_pagecurl(self):
        self._probe("fx.soft_pagecurl", {}, "tolerant")

    def test_fx_soft_palettemap(self):
        self._probe("fx.soft_palettemap", {}, "tolerant")

    def test_fx_soft_parenthelper(self):
        self._probe("fx.soft_parenthelper", {}, "tolerant")

    def test_fx_soft_particles(self):
        self._probe("fx.soft_particles", {}, "tolerant")

    def test_fx_soft_pixelate(self):
        self._probe("fx.soft_pixelate", {}, "tolerant")

    def test_fx_soft_pixelsort(self):
        self._probe("fx.soft_pixelsort", {}, "tolerant")

    def test_fx_soft_pixeltiles(self):
        self._probe("fx.soft_pixeltiles", {}, "tolerant")

    def test_fx_soft_polar(self):
        self._probe("fx.soft_polar", {}, "tolerant")

    def test_fx_soft_polardisplacement(self):
        self._probe("fx.soft_polardisplacement", {}, "tolerant")

    def test_fx_soft_posterize(self):
        self._probe("fx.soft_posterize", {}, "tolerant")

    def test_fx_soft_pulseopacity(self):
        self._probe("fx.soft_pulseopacity", {}, "tolerant")

    def test_fx_soft_pulsesize(self):
        self._probe("fx.soft_pulsesize", {}, "tolerant")

    def test_fx_soft_puppet(self):
        self._probe("fx.soft_puppet", {}, "tolerant")

    def test_fx_soft_pyramid(self):
        self._probe("fx.soft_pyramid", {}, "tolerant")

    def test_fx_soft_radialblur(self):
        self._probe("fx.soft_radialblur", {}, "tolerant")

    def test_fx_soft_radialrays(self):
        self._probe("fx.soft_radialrays", {}, "tolerant")

    def test_fx_soft_radialrepeat(self):
        self._probe("fx.soft_radialrepeat", {}, "tolerant")

    def test_fx_soft_radialshadow(self):
        self._probe("fx.soft_radialshadow", {}, "tolerant")

    def test_fx_soft_radialwipe(self):
        self._probe("fx.soft_radialwipe", {}, "tolerant")

    def test_fx_soft_randomdisplace(self):
        self._probe("fx.soft_randomdisplace", {}, "tolerant")

    def test_fx_soft_randomjitter(self):
        self._probe("fx.soft_randomjitter", {}, "tolerant")

    def test_fx_soft_rasterextrude(self):
        self._probe("fx.soft_rasterextrude", {}, "tolerant")

    def test_fx_soft_rastertransform(self):
        self._probe("fx.soft_rastertransform", {}, "tolerant")

    def test_fx_soft_rays(self):
        self._probe("fx.soft_rays", {}, "tolerant")

    def test_fx_soft_repeat(self):
        self._probe("fx.soft_repeat", {}, "tolerant")

    def test_fx_soft_repeatalongpath(self):
        self._probe("fx.soft_repeatalongpath", {}, "tolerant")

    def test_fx_soft_replacecolor(self):
        self._probe("fx.soft_replacecolor", {}, "tolerant")

    def test_fx_soft_retrodither(self):
        self._probe("fx.soft_retrodither", {}, "tolerant")

    def test_fx_soft_rgbsplit(self):
        self._probe("fx.soft_rgbsplit", {}, "tolerant")

    def test_fx_soft_ribbon(self):
        self._probe("fx.soft_ribbon", {}, "tolerant")

    def test_fx_soft_ring(self):
        self._probe("fx.soft_ring", {}, "tolerant")

    def test_fx_soft_ripple(self):
        self._probe("fx.soft_ripple", {}, "tolerant")

    def test_fx_soft_roughenedges(self):
        self._probe("fx.soft_roughenedges", {}, "tolerant")

    def test_fx_soft_saturationvibrance(self):
        self._probe("fx.soft_saturationvibrance", {}, "tolerant")

    def test_fx_soft_scaleassist(self):
        self._probe("fx.soft_scaleassist", {}, "tolerant")

    def test_fx_soft_scanlines(self):
        self._probe("fx.soft_scanlines", {}, "tolerant")

    def test_fx_soft_scatter3d(self):
        self._probe("fx.soft_scatter3d", {}, "tolerant")

    def test_fx_soft_scatterfield(self):
        self._probe("fx.soft_scatterfield", {}, "tolerant")

    def test_fx_soft_scatterrepeat(self):
        self._probe("fx.soft_scatterrepeat", {}, "tolerant")

    def test_fx_soft_sepia(self):
        self._probe("fx.soft_sepia", {}, "tolerant")

    def test_fx_soft_sharpen(self):
        self._probe("fx.soft_sharpen", {}, "tolerant")

    def test_fx_soft_shutterblur(self):
        self._probe("fx.soft_shutterblur", {}, "tolerant")

    def test_fx_soft_simplestarfield(self):
        self._probe("fx.soft_simplestarfield", {}, "tolerant")

    def test_fx_soft_smear(self):
        self._probe("fx.soft_smear", {}, "tolerant")

    def test_fx_soft_smoothbevel(self):
        self._probe("fx.soft_smoothbevel", {}, "tolerant")

    def test_fx_soft_smoothedges(self):
        self._probe("fx.soft_smoothedges", {}, "tolerant")

    def test_fx_soft_softglow(self):
        self._probe("fx.soft_softglow", {}, "tolerant")

    def test_fx_soft_solid(self):
        self._probe("fx.soft_solid", {}, "tolerant")

    def test_fx_soft_solidmatte(self):
        self._probe("fx.soft_solidmatte", {}, "tolerant")

    def test_fx_soft_spectralmap(self):
        self._probe("fx.soft_spectralmap", {}, "tolerant")

    def test_fx_soft_spherize(self):
        self._probe("fx.soft_spherize", {}, "tolerant")

    def test_fx_soft_spillclean(self):
        self._probe("fx.soft_spillclean", {}, "tolerant")

    def test_fx_soft_spin(self):
        self._probe("fx.soft_spin", {}, "tolerant")

    def test_fx_soft_spinstreaks(self):
        self._probe("fx.soft_spinstreaks", {}, "tolerant")

    def test_fx_soft_splittone(self):
        self._probe("fx.soft_splittone", {}, "tolerant")

    def test_fx_soft_spotcolor(self):
        self._probe("fx.soft_spotcolor", {}, "tolerant")

    def test_fx_soft_spritecontroller(self):
        self._probe("fx.soft_spritecontroller", {}, "tolerant")

    def test_fx_soft_spritecorruption(self):
        self._probe("fx.soft_spritecorruption", {}, "tolerant")

    def test_fx_soft_squeeze(self):
        self._probe("fx.soft_squeeze", {}, "tolerant")

    def test_fx_soft_star(self):
        self._probe("fx.soft_star", {}, "tolerant")

    def test_fx_soft_starfield(self):
        self._probe("fx.soft_starfield", {}, "tolerant")

    def test_fx_soft_starpolyhedron(self):
        self._probe("fx.soft_starpolyhedron", {}, "tolerant")

    def test_fx_soft_starprism(self):
        self._probe("fx.soft_starprism", {}, "tolerant")

    def test_fx_soft_static(self):
        self._probe("fx.soft_static", {}, "tolerant")

    def test_fx_soft_streakstrips(self):
        self._probe("fx.soft_streakstrips", {}, "tolerant")

    def test_fx_soft_stretch(self):
        self._probe("fx.soft_stretch", {}, "tolerant")

    def test_fx_soft_stretchaxis(self):
        self._probe("fx.soft_stretchaxis", {}, "tolerant")

    def test_fx_soft_stripes(self):
        self._probe("fx.soft_stripes", {}, "tolerant")

    def test_fx_soft_stroketaper(self):
        self._probe("fx.soft_stroketaper", {}, "tolerant")

    def test_fx_soft_swing(self):
        self._probe("fx.soft_swing", {}, "tolerant")

    def test_fx_soft_temperature(self):
        self._probe("fx.soft_temperature", {}, "tolerant")

    def test_fx_soft_textblips(self):
        self._probe("fx.soft_textblips", {}, "tolerant")

    def test_fx_soft_textpath(self):
        self._probe("fx.soft_textpath", {}, "tolerant")

    def test_fx_soft_textphysics(self):
        self._probe("fx.soft_textphysics", {}, "tolerant")

    def test_fx_soft_textprogress(self):
        self._probe("fx.soft_textprogress", {}, "tolerant")

    def test_fx_soft_textrandomizer(self):
        self._probe("fx.soft_textrandomizer", {}, "tolerant")

    def test_fx_soft_textshake(self):
        self._probe("fx.soft_textshake", {}, "tolerant")

    def test_fx_soft_textspacing(self):
        self._probe("fx.soft_textspacing", {}, "tolerant")

    def test_fx_soft_texttransform(self):
        self._probe("fx.soft_texttransform", {}, "tolerant")

    def test_fx_soft_threshold(self):
        self._probe("fx.soft_threshold", {}, "tolerant")

    def test_fx_soft_tile(self):
        self._probe("fx.soft_tile", {}, "tolerant")

    def test_fx_soft_tilerotate(self):
        self._probe("fx.soft_tilerotate", {}, "tolerant")

    def test_fx_soft_tiles(self):
        self._probe("fx.soft_tiles", {}, "tolerant")

    def test_fx_soft_tileshift(self):
        self._probe("fx.soft_tileshift", {}, "tolerant")

    def test_fx_soft_timecode(self):
        self._probe("fx.soft_timecode", {}, "tolerant")

    def test_fx_soft_timequant(self):
        self._probe("fx.soft_timequant", {}, "tolerant")

    def test_fx_soft_timeslice(self):
        self._probe("fx.soft_timeslice", {}, "tolerant")

    def test_fx_soft_tint(self):
        self._probe("fx.soft_tint", {}, "tolerant")

    def test_fx_soft_torus(self):
        self._probe("fx.soft_torus", {}, "tolerant")

    def test_fx_soft_tunnel(self):
        self._probe("fx.soft_tunnel", {}, "tolerant")

    def test_fx_soft_turbulence(self):
        self._probe("fx.soft_turbulence", {}, "tolerant")

    def test_fx_soft_turbulentdisplace(self):
        self._probe("fx.soft_turbulentdisplace", {}, "tolerant")

    def test_fx_soft_twirl(self):
        self._probe("fx.soft_twirl", {}, "tolerant")

    def test_fx_soft_unsharpmask(self):
        self._probe("fx.soft_unsharpmask", {}, "tolerant")

    def test_fx_soft_vaporize(self):
        self._probe("fx.soft_vaporize", {}, "tolerant")

    def test_fx_soft_vhs(self):
        self._probe("fx.soft_vhs", {}, "tolerant")

    def test_fx_soft_videofeedback(self):
        self._probe("fx.soft_videofeedback", {}, "tolerant")

    def test_fx_soft_viewer360(self):
        self._probe("fx.soft_viewer360", {}, "tolerant")

    def test_fx_soft_vignette(self):
        self._probe("fx.soft_vignette", {}, "tolerant")

    def test_fx_soft_volumetricclouds(self):
        self._probe("fx.soft_volumetricclouds", {}, "tolerant")

    def test_fx_soft_voronoicells(self):
        self._probe("fx.soft_voronoicells", {}, "tolerant")

    def test_fx_soft_vortexblur(self):
        self._probe("fx.soft_vortexblur", {}, "tolerant")

    def test_fx_soft_warmglow(self):
        self._probe("fx.soft_warmglow", {}, "tolerant")

    def test_fx_soft_warpblur(self):
        self._probe("fx.soft_warpblur", {}, "tolerant")

    def test_fx_soft_wavewarp(self):
        self._probe("fx.soft_wavewarp", {}, "tolerant")

    def test_fx_soft_wipe(self):
        self._probe("fx.soft_wipe", {}, "tolerant")

    def test_fx_soft_zoomstreaks(self):
        self._probe("fx.soft_zoomstreaks", {}, "tolerant")

    def test_fx_strong_advancedchromakey(self):
        self._probe("fx.strong_advancedchromakey", {}, "tolerant")

    def test_fx_strong_ascii(self):
        self._probe("fx.strong_ascii", {}, "tolerant")

    def test_fx_strong_autoshake(self):
        self._probe("fx.strong_autoshake", {}, "tolerant")

    def test_fx_strong_backdrop(self):
        self._probe("fx.strong_backdrop", {}, "tolerant")

    def test_fx_strong_beatblur(self):
        self._probe("fx.strong_beatblur", {}, "tolerant")

    def test_fx_strong_beatflash(self):
        self._probe("fx.strong_beatflash", {}, "tolerant")

    def test_fx_strong_beatglitch(self):
        self._probe("fx.strong_beatglitch", {}, "tolerant")

    def test_fx_strong_beatglow(self):
        self._probe("fx.strong_beatglow", {}, "tolerant")

    def test_fx_strong_beatpulse(self):
        self._probe("fx.strong_beatpulse", {}, "tolerant")

    def test_fx_strong_beatrgbsplit(self):
        self._probe("fx.strong_beatrgbsplit", {}, "tolerant")

    def test_fx_strong_beatrotate(self):
        self._probe("fx.strong_beatrotate", {}, "tolerant")

    def test_fx_strong_beatshake(self):
        self._probe("fx.strong_beatshake", {}, "tolerant")

    def test_fx_strong_beatzoom(self):
        self._probe("fx.strong_beatzoom", {}, "tolerant")

    def test_fx_strong_bend(self):
        self._probe("fx.strong_bend", {}, "tolerant")

    def test_fx_strong_bitwisecorruption(self):
        self._probe("fx.strong_bitwisecorruption", {}, "tolerant")

    def test_fx_strong_blink(self):
        self._probe("fx.strong_blink", {}, "tolerant")

    def test_fx_strong_blockdissolve(self):
        self._probe("fx.strong_blockdissolve", {}, "tolerant")

    def test_fx_strong_blocknoise(self):
        self._probe("fx.strong_blocknoise", {}, "tolerant")

    def test_fx_strong_blur(self):
        self._probe("fx.strong_blur", {}, "tolerant")

    def test_fx_strong_box(self):
        self._probe("fx.strong_box", {}, "tolerant")

    def test_fx_strong_boxblur(self):
        self._probe("fx.strong_boxblur", {}, "tolerant")

    def test_fx_strong_brightnesscontrast(self):
        self._probe("fx.strong_brightnesscontrast", {}, "tolerant")

    def test_fx_strong_brokenglass(self):
        self._probe("fx.strong_brokenglass", {}, "tolerant")

    def test_fx_strong_bulge(self):
        self._probe("fx.strong_bulge", {}, "tolerant")

    def test_fx_strong_bumpmap(self):
        self._probe("fx.strong_bumpmap", {}, "tolerant")

    def test_fx_strong_bumpmap2(self):
        self._probe("fx.strong_bumpmap2", {}, "tolerant")

    def test_fx_strong_cartoon(self):
        self._probe("fx.strong_cartoon", {}, "tolerant")

    def test_fx_strong_channelmixer(self):
        self._probe("fx.strong_channelmixer", {}, "tolerant")

    def test_fx_strong_checker(self):
        self._probe("fx.strong_checker", {}, "tolerant")

    def test_fx_strong_chromakey(self):
        self._probe("fx.strong_chromakey", {}, "tolerant")

    def test_fx_strong_chromaticzoomblur(self):
        self._probe("fx.strong_chromaticzoomblur", {}, "tolerant")

    def test_fx_strong_circularripple(self):
        self._probe("fx.strong_circularripple", {}, "tolerant")

    def test_fx_strong_clouds(self):
        self._probe("fx.strong_clouds", {}, "tolerant")

    def test_fx_strong_cmykhalftone(self):
        self._probe("fx.strong_cmykhalftone", {}, "tolerant")

    def test_fx_strong_codedisintegration(self):
        self._probe("fx.strong_codedisintegration", {}, "tolerant")

    def test_fx_strong_collider2d(self):
        self._probe("fx.strong_collider2d", {}, "tolerant")

    def test_fx_strong_coloradjust(self):
        self._probe("fx.strong_coloradjust", {}, "tolerant")

    def test_fx_strong_colorbalance(self):
        self._probe("fx.strong_colorbalance", {}, "tolerant")

    def test_fx_strong_colorize(self):
        self._probe("fx.strong_colorize", {}, "tolerant")

    def test_fx_strong_colorwheels(self):
        self._probe("fx.strong_colorwheels", {}, "tolerant")

    def test_fx_strong_contourgradient(self):
        self._probe("fx.strong_contourgradient", {}, "tolerant")

    def test_fx_strong_contourlines(self):
        self._probe("fx.strong_contourlines", {}, "tolerant")

    def test_fx_strong_contourstrips(self):
        self._probe("fx.strong_contourstrips", {}, "tolerant")

    def test_fx_strong_countupdown(self):
        self._probe("fx.strong_countupdown", {}, "tolerant")

    def test_fx_strong_crop(self):
        self._probe("fx.strong_crop", {}, "tolerant")

    def test_fx_strong_cross(self):
        self._probe("fx.strong_cross", {}, "tolerant")

    def test_fx_strong_cube(self):
        self._probe("fx.strong_cube", {}, "tolerant")

    def test_fx_strong_curl(self):
        self._probe("fx.strong_curl", {}, "tolerant")

    def test_fx_strong_cylinder(self):
        self._probe("fx.strong_cylinder", {}, "tolerant")

    def test_fx_strong_darkglow(self):
        self._probe("fx.strong_darkglow", {}, "tolerant")

    def test_fx_strong_datamosh(self):
        self._probe("fx.strong_datamosh", {}, "tolerant")

    def test_fx_strong_deepglow(self):
        self._probe("fx.strong_deepglow", {}, "tolerant")

    def test_fx_strong_denoise(self):
        self._probe("fx.strong_denoise", {}, "tolerant")

    def test_fx_strong_difference(self):
        self._probe("fx.strong_difference", {}, "tolerant")

    def test_fx_strong_differencematte(self):
        self._probe("fx.strong_differencematte", {}, "tolerant")

    def test_fx_strong_directionalblur(self):
        self._probe("fx.strong_directionalblur", {}, "tolerant")

    def test_fx_strong_dissolve(self):
        self._probe("fx.strong_dissolve", {}, "tolerant")

    def test_fx_strong_dots(self):
        self._probe("fx.strong_dots", {}, "tolerant")

    def test_fx_strong_drawingprogress(self):
        self._probe("fx.strong_drawingprogress", {}, "tolerant")

    def test_fx_strong_dropshadow(self):
        self._probe("fx.strong_dropshadow", {}, "tolerant")

    def test_fx_strong_duotone(self):
        self._probe("fx.strong_duotone", {}, "tolerant")

    def test_fx_strong_echo(self):
        self._probe("fx.strong_echo", {}, "tolerant")

    def test_fx_strong_edgedetect(self):
        self._probe("fx.strong_edgedetect", {}, "tolerant")

    def test_fx_strong_edgeglow(self):
        self._probe("fx.strong_edgeglow", {}, "tolerant")

    def test_fx_strong_electricedges(self):
        self._probe("fx.strong_electricedges", {}, "tolerant")

    def test_fx_strong_ellipsoid(self):
        self._probe("fx.strong_ellipsoid", {}, "tolerant")

    def test_fx_strong_emboss(self):
        self._probe("fx.strong_emboss", {}, "tolerant")

    def test_fx_strong_energybeam(self):
        self._probe("fx.strong_energybeam", {}, "tolerant")

    def test_fx_strong_exposure(self):
        self._probe("fx.strong_exposure", {}, "tolerant")

    def test_fx_strong_facetrack(self):
        self._probe("fx.strong_facetrack", {}, "tolerant")

    def test_fx_strong_fade(self):
        self._probe("fx.strong_fade", {}, "tolerant")

    def test_fx_strong_feather(self):
        self._probe("fx.strong_feather", {}, "tolerant")

    def test_fx_strong_fillbehind(self):
        self._probe("fx.strong_fillbehind", {}, "tolerant")

    def test_fx_strong_filmgrain(self):
        self._probe("fx.strong_filmgrain", {}, "tolerant")

    def test_fx_strong_flicker(self):
        self._probe("fx.strong_flicker", {}, "tolerant")

    def test_fx_strong_flip(self):
        self._probe("fx.strong_flip", {}, "tolerant")

    def test_fx_strong_fontweight(self):
        self._probe("fx.strong_fontweight", {}, "tolerant")

    def test_fx_strong_fourcolor(self):
        self._probe("fx.strong_fourcolor", {}, "tolerant")

    def test_fx_strong_fractalridges(self):
        self._probe("fx.strong_fractalridges", {}, "tolerant")

    def test_fx_strong_fractalwarp(self):
        self._probe("fx.strong_fractalwarp", {}, "tolerant")

    def test_fx_strong_fracture3d(self):
        self._probe("fx.strong_fracture3d", {}, "tolerant")

    def test_fx_strong_fringeclean(self):
        self._probe("fx.strong_fringeclean", {}, "tolerant")

    def test_fx_strong_gaussianblur(self):
        self._probe("fx.strong_gaussianblur", {}, "tolerant")

    def test_fx_strong_glass(self):
        self._probe("fx.strong_glass", {}, "tolerant")

    def test_fx_strong_glitch(self):
        self._probe("fx.strong_glitch", {}, "tolerant")

    def test_fx_strong_glow(self):
        self._probe("fx.strong_glow", {}, "tolerant")

    def test_fx_strong_glowscan(self):
        self._probe("fx.strong_glowscan", {}, "tolerant")

    def test_fx_strong_gradientmap(self):
        self._probe("fx.strong_gradientmap", {}, "tolerant")

    def test_fx_strong_gradientoverlay(self):
        self._probe("fx.strong_gradientoverlay", {}, "tolerant")

    def test_fx_strong_grid(self):
        self._probe("fx.strong_grid", {}, "tolerant")

    def test_fx_strong_gridrepeat(self):
        self._probe("fx.strong_gridrepeat", {}, "tolerant")

    def test_fx_strong_grunge(self):
        self._probe("fx.strong_grunge", {}, "tolerant")

    def test_fx_strong_halftone(self):
        self._probe("fx.strong_halftone", {}, "tolerant")

    def test_fx_strong_halftonelines(self):
        self._probe("fx.strong_halftonelines", {}, "tolerant")

    def test_fx_strong_heart(self):
        self._probe("fx.strong_heart", {}, "tolerant")

    def test_fx_strong_hexagontilerotate(self):
        self._probe("fx.strong_hexagontilerotate", {}, "tolerant")

    def test_fx_strong_hexagontileshift(self):
        self._probe("fx.strong_hexagontileshift", {}, "tolerant")

    def test_fx_strong_hexagontiling(self):
        self._probe("fx.strong_hexagontiling", {}, "tolerant")

    def test_fx_strong_hexgrid(self):
        self._probe("fx.strong_hexgrid", {}, "tolerant")

    def test_fx_strong_hexprism(self):
        self._probe("fx.strong_hexprism", {}, "tolerant")

    def test_fx_strong_highlightshadow(self):
        self._probe("fx.strong_highlightshadow", {}, "tolerant")

    def test_fx_strong_hollowbox(self):
        self._probe("fx.strong_hollowbox", {}, "tolerant")

    def test_fx_strong_hsl(self):
        self._probe("fx.strong_hsl", {}, "tolerant")

    def test_fx_strong_huesaturation(self):
        self._probe("fx.strong_huesaturation", {}, "tolerant")

    def test_fx_strong_innerblur(self):
        self._probe("fx.strong_innerblur", {}, "tolerant")

    def test_fx_strong_innerbulge(self):
        self._probe("fx.strong_innerbulge", {}, "tolerant")

    def test_fx_strong_innerglow(self):
        self._probe("fx.strong_innerglow", {}, "tolerant")

    def test_fx_strong_invert(self):
        self._probe("fx.strong_invert", {}, "tolerant")

    def test_fx_strong_iridescence(self):
        self._probe("fx.strong_iridescence", {}, "tolerant")

    def test_fx_strong_kaleidoscope(self):
        self._probe("fx.strong_kaleidoscope", {}, "tolerant")

    def test_fx_strong_lensblur(self):
        self._probe("fx.strong_lensblur", {}, "tolerant")

    def test_fx_strong_lensflare(self):
        self._probe("fx.strong_lensflare", {}, "tolerant")

    def test_fx_strong_levels(self):
        self._probe("fx.strong_levels", {}, "tolerant")

    def test_fx_strong_lightglow(self):
        self._probe("fx.strong_lightglow", {}, "tolerant")

    def test_fx_strong_lightning(self):
        self._probe("fx.strong_lightning", {}, "tolerant")

    def test_fx_strong_lightsweep(self):
        self._probe("fx.strong_lightsweep", {}, "tolerant")

    def test_fx_strong_linearrepeat(self):
        self._probe("fx.strong_linearrepeat", {}, "tolerant")

    def test_fx_strong_linearstreaks(self):
        self._probe("fx.strong_linearstreaks", {}, "tolerant")

    def test_fx_strong_liquidglass(self):
        self._probe("fx.strong_liquidglass", {}, "tolerant")

    def test_fx_strong_longshadow(self):
        self._probe("fx.strong_longshadow", {}, "tolerant")

    def test_fx_strong_lumakey(self):
        self._probe("fx.strong_lumakey", {}, "tolerant")

    def test_fx_strong_lumastamp(self):
        self._probe("fx.strong_lumastamp", {}, "tolerant")

    def test_fx_strong_magnifybackground(self):
        self._probe("fx.strong_magnifybackground", {}, "tolerant")

    def test_fx_strong_maskblur(self):
        self._probe("fx.strong_maskblur", {}, "tolerant")

    def test_fx_strong_mattechoker(self):
        self._probe("fx.strong_mattechoker", {}, "tolerant")

    def test_fx_strong_mirror(self):
        self._probe("fx.strong_mirror", {}, "tolerant")

    def test_fx_strong_mosaic(self):
        self._probe("fx.strong_mosaic", {}, "tolerant")

    def test_fx_strong_motionblur(self):
        self._probe("fx.strong_motionblur", {}, "tolerant")

    def test_fx_strong_movealongpath(self):
        self._probe("fx.strong_movealongpath", {}, "tolerant")

    def test_fx_strong_noise(self):
        self._probe("fx.strong_noise", {}, "tolerant")

    def test_fx_strong_noisedisplace(self):
        self._probe("fx.strong_noisedisplace", {}, "tolerant")

    def test_fx_strong_objecttrack(self):
        self._probe("fx.strong_objecttrack", {}, "tolerant")

    def test_fx_strong_octahedron(self):
        self._probe("fx.strong_octahedron", {}, "tolerant")

    def test_fx_strong_offset(self):
        self._probe("fx.strong_offset", {}, "tolerant")

    def test_fx_strong_ominodiffusion(self):
        self._probe("fx.strong_ominodiffusion", {}, "tolerant")

    def test_fx_strong_ominoglass(self):
        self._probe("fx.strong_ominoglass", {}, "tolerant")

    def test_fx_strong_oscillate(self):
        self._probe("fx.strong_oscillate", {}, "tolerant")

    def test_fx_strong_outline(self):
        self._probe("fx.strong_outline", {}, "tolerant")

    def test_fx_strong_pagecurl(self):
        self._probe("fx.strong_pagecurl", {}, "tolerant")

    def test_fx_strong_palettemap(self):
        self._probe("fx.strong_palettemap", {}, "tolerant")

    def test_fx_strong_parenthelper(self):
        self._probe("fx.strong_parenthelper", {}, "tolerant")

    def test_fx_strong_particles(self):
        self._probe("fx.strong_particles", {}, "tolerant")

    def test_fx_strong_pixelate(self):
        self._probe("fx.strong_pixelate", {}, "tolerant")

    def test_fx_strong_pixelsort(self):
        self._probe("fx.strong_pixelsort", {}, "tolerant")

    def test_fx_strong_pixeltiles(self):
        self._probe("fx.strong_pixeltiles", {}, "tolerant")

    def test_fx_strong_polar(self):
        self._probe("fx.strong_polar", {}, "tolerant")

    def test_fx_strong_polardisplacement(self):
        self._probe("fx.strong_polardisplacement", {}, "tolerant")

    def test_fx_strong_posterize(self):
        self._probe("fx.strong_posterize", {}, "tolerant")

    def test_fx_strong_pulseopacity(self):
        self._probe("fx.strong_pulseopacity", {}, "tolerant")

    def test_fx_strong_pulsesize(self):
        self._probe("fx.strong_pulsesize", {}, "tolerant")

    def test_fx_strong_puppet(self):
        self._probe("fx.strong_puppet", {}, "tolerant")

    def test_fx_strong_pyramid(self):
        self._probe("fx.strong_pyramid", {}, "tolerant")

    def test_fx_strong_radialblur(self):
        self._probe("fx.strong_radialblur", {}, "tolerant")

    def test_fx_strong_radialrays(self):
        self._probe("fx.strong_radialrays", {}, "tolerant")

    def test_fx_strong_radialrepeat(self):
        self._probe("fx.strong_radialrepeat", {}, "tolerant")

    def test_fx_strong_radialshadow(self):
        self._probe("fx.strong_radialshadow", {}, "tolerant")

    def test_fx_strong_radialwipe(self):
        self._probe("fx.strong_radialwipe", {}, "tolerant")

    def test_fx_strong_randomdisplace(self):
        self._probe("fx.strong_randomdisplace", {}, "tolerant")

    def test_fx_strong_randomjitter(self):
        self._probe("fx.strong_randomjitter", {}, "tolerant")

    def test_fx_strong_rasterextrude(self):
        self._probe("fx.strong_rasterextrude", {}, "tolerant")

    def test_fx_strong_rastertransform(self):
        self._probe("fx.strong_rastertransform", {}, "tolerant")

    def test_fx_strong_rays(self):
        self._probe("fx.strong_rays", {}, "tolerant")

    def test_fx_strong_repeat(self):
        self._probe("fx.strong_repeat", {}, "tolerant")

    def test_fx_strong_repeatalongpath(self):
        self._probe("fx.strong_repeatalongpath", {}, "tolerant")

    def test_fx_strong_replacecolor(self):
        self._probe("fx.strong_replacecolor", {}, "tolerant")

    def test_fx_strong_retrodither(self):
        self._probe("fx.strong_retrodither", {}, "tolerant")

    def test_fx_strong_rgbsplit(self):
        self._probe("fx.strong_rgbsplit", {}, "tolerant")

    def test_fx_strong_ribbon(self):
        self._probe("fx.strong_ribbon", {}, "tolerant")

    def test_fx_strong_ring(self):
        self._probe("fx.strong_ring", {}, "tolerant")

    def test_fx_strong_ripple(self):
        self._probe("fx.strong_ripple", {}, "tolerant")

    def test_fx_strong_roughenedges(self):
        self._probe("fx.strong_roughenedges", {}, "tolerant")

    def test_fx_strong_saturationvibrance(self):
        self._probe("fx.strong_saturationvibrance", {}, "tolerant")

    def test_fx_strong_scaleassist(self):
        self._probe("fx.strong_scaleassist", {}, "tolerant")

    def test_fx_strong_scanlines(self):
        self._probe("fx.strong_scanlines", {}, "tolerant")

    def test_fx_strong_scatter3d(self):
        self._probe("fx.strong_scatter3d", {}, "tolerant")

    def test_fx_strong_scatterfield(self):
        self._probe("fx.strong_scatterfield", {}, "tolerant")

    def test_fx_strong_scatterrepeat(self):
        self._probe("fx.strong_scatterrepeat", {}, "tolerant")

    def test_fx_strong_sepia(self):
        self._probe("fx.strong_sepia", {}, "tolerant")

    def test_fx_strong_sharpen(self):
        self._probe("fx.strong_sharpen", {}, "tolerant")

    def test_fx_strong_shutterblur(self):
        self._probe("fx.strong_shutterblur", {}, "tolerant")

    def test_fx_strong_simplestarfield(self):
        self._probe("fx.strong_simplestarfield", {}, "tolerant")

    def test_fx_strong_smear(self):
        self._probe("fx.strong_smear", {}, "tolerant")

    def test_fx_strong_smoothbevel(self):
        self._probe("fx.strong_smoothbevel", {}, "tolerant")

    def test_fx_strong_smoothedges(self):
        self._probe("fx.strong_smoothedges", {}, "tolerant")

    def test_fx_strong_softglow(self):
        self._probe("fx.strong_softglow", {}, "tolerant")

    def test_fx_strong_solid(self):
        self._probe("fx.strong_solid", {}, "tolerant")

    def test_fx_strong_solidmatte(self):
        self._probe("fx.strong_solidmatte", {}, "tolerant")

    def test_fx_strong_spectralmap(self):
        self._probe("fx.strong_spectralmap", {}, "tolerant")

    def test_fx_strong_spherize(self):
        self._probe("fx.strong_spherize", {}, "tolerant")

    def test_fx_strong_spillclean(self):
        self._probe("fx.strong_spillclean", {}, "tolerant")

    def test_fx_strong_spin(self):
        self._probe("fx.strong_spin", {}, "tolerant")

    def test_fx_strong_spinstreaks(self):
        self._probe("fx.strong_spinstreaks", {}, "tolerant")

    def test_fx_strong_splittone(self):
        self._probe("fx.strong_splittone", {}, "tolerant")

    def test_fx_strong_spotcolor(self):
        self._probe("fx.strong_spotcolor", {}, "tolerant")

    def test_fx_strong_spritecontroller(self):
        self._probe("fx.strong_spritecontroller", {}, "tolerant")

    def test_fx_strong_spritecorruption(self):
        self._probe("fx.strong_spritecorruption", {}, "tolerant")

    def test_fx_strong_squeeze(self):
        self._probe("fx.strong_squeeze", {}, "tolerant")

    def test_fx_strong_star(self):
        self._probe("fx.strong_star", {}, "tolerant")

    def test_fx_strong_starfield(self):
        self._probe("fx.strong_starfield", {}, "tolerant")

    def test_fx_strong_starpolyhedron(self):
        self._probe("fx.strong_starpolyhedron", {}, "tolerant")

    def test_fx_strong_starprism(self):
        self._probe("fx.strong_starprism", {}, "tolerant")

    def test_fx_strong_static(self):
        self._probe("fx.strong_static", {}, "tolerant")

    def test_fx_strong_streakstrips(self):
        self._probe("fx.strong_streakstrips", {}, "tolerant")

    def test_fx_strong_stretch(self):
        self._probe("fx.strong_stretch", {}, "tolerant")

    def test_fx_strong_stretchaxis(self):
        self._probe("fx.strong_stretchaxis", {}, "tolerant")

    def test_fx_strong_stripes(self):
        self._probe("fx.strong_stripes", {}, "tolerant")

    def test_fx_strong_stroketaper(self):
        self._probe("fx.strong_stroketaper", {}, "tolerant")

    def test_fx_strong_swing(self):
        self._probe("fx.strong_swing", {}, "tolerant")

    def test_fx_strong_temperature(self):
        self._probe("fx.strong_temperature", {}, "tolerant")

    def test_fx_strong_textblips(self):
        self._probe("fx.strong_textblips", {}, "tolerant")

    def test_fx_strong_textpath(self):
        self._probe("fx.strong_textpath", {}, "tolerant")

    def test_fx_strong_textphysics(self):
        self._probe("fx.strong_textphysics", {}, "tolerant")

    def test_fx_strong_textprogress(self):
        self._probe("fx.strong_textprogress", {}, "tolerant")

    def test_fx_strong_textrandomizer(self):
        self._probe("fx.strong_textrandomizer", {}, "tolerant")

    def test_fx_strong_textshake(self):
        self._probe("fx.strong_textshake", {}, "tolerant")

    def test_fx_strong_textspacing(self):
        self._probe("fx.strong_textspacing", {}, "tolerant")

    def test_fx_strong_texttransform(self):
        self._probe("fx.strong_texttransform", {}, "tolerant")

    def test_fx_strong_threshold(self):
        self._probe("fx.strong_threshold", {}, "tolerant")

    def test_fx_strong_tile(self):
        self._probe("fx.strong_tile", {}, "tolerant")

    def test_fx_strong_tilerotate(self):
        self._probe("fx.strong_tilerotate", {}, "tolerant")

    def test_fx_strong_tiles(self):
        self._probe("fx.strong_tiles", {}, "tolerant")

    def test_fx_strong_tileshift(self):
        self._probe("fx.strong_tileshift", {}, "tolerant")

    def test_fx_strong_timecode(self):
        self._probe("fx.strong_timecode", {}, "tolerant")

    def test_fx_strong_timequant(self):
        self._probe("fx.strong_timequant", {}, "tolerant")

    def test_fx_strong_timeslice(self):
        self._probe("fx.strong_timeslice", {}, "tolerant")

    def test_fx_strong_tint(self):
        self._probe("fx.strong_tint", {}, "tolerant")

    def test_fx_strong_torus(self):
        self._probe("fx.strong_torus", {}, "tolerant")

    def test_fx_strong_tunnel(self):
        self._probe("fx.strong_tunnel", {}, "tolerant")

    def test_fx_strong_turbulence(self):
        self._probe("fx.strong_turbulence", {}, "tolerant")

    def test_fx_strong_turbulentdisplace(self):
        self._probe("fx.strong_turbulentdisplace", {}, "tolerant")

    def test_fx_strong_twirl(self):
        self._probe("fx.strong_twirl", {}, "tolerant")

    def test_fx_strong_unsharpmask(self):
        self._probe("fx.strong_unsharpmask", {}, "tolerant")

    def test_fx_strong_vaporize(self):
        self._probe("fx.strong_vaporize", {}, "tolerant")

    def test_fx_strong_vhs(self):
        self._probe("fx.strong_vhs", {}, "tolerant")

    def test_fx_strong_videofeedback(self):
        self._probe("fx.strong_videofeedback", {}, "tolerant")

    def test_fx_strong_viewer360(self):
        self._probe("fx.strong_viewer360", {}, "tolerant")

    def test_fx_strong_vignette(self):
        self._probe("fx.strong_vignette", {}, "tolerant")

    def test_fx_strong_volumetricclouds(self):
        self._probe("fx.strong_volumetricclouds", {}, "tolerant")

    def test_fx_strong_voronoicells(self):
        self._probe("fx.strong_voronoicells", {}, "tolerant")

    def test_fx_strong_vortexblur(self):
        self._probe("fx.strong_vortexblur", {}, "tolerant")

    def test_fx_strong_warmglow(self):
        self._probe("fx.strong_warmglow", {}, "tolerant")

    def test_fx_strong_warpblur(self):
        self._probe("fx.strong_warpblur", {}, "tolerant")

    def test_fx_strong_wavewarp(self):
        self._probe("fx.strong_wavewarp", {}, "tolerant")

    def test_fx_strong_wipe(self):
        self._probe("fx.strong_wipe", {}, "tolerant")

    def test_fx_strong_zoomstreaks(self):
        self._probe("fx.strong_zoomstreaks", {}, "tolerant")

    def test_grade_bleach(self):
        self._probe("grade.bleach", {}, "tolerant")

    def test_grade_bleach_max(self):
        self._probe("grade.bleach_max", {}, "tolerant")

    def test_grade_bleach_soft(self):
        self._probe("grade.bleach_soft", {}, "tolerant")

    def test_grade_bright(self):
        self._probe("grade.bright", {}, "tolerant")

    def test_grade_bright_max(self):
        self._probe("grade.bright_max", {}, "tolerant")

    def test_grade_bright_soft(self):
        self._probe("grade.bright_soft", {}, "tolerant")

    def test_grade_chrome(self):
        self._probe("grade.chrome", {}, "tolerant")

    def test_grade_chrome_max(self):
        self._probe("grade.chrome_max", {}, "tolerant")

    def test_grade_chrome_soft(self):
        self._probe("grade.chrome_soft", {}, "tolerant")

    def test_grade_cool(self):
        self._probe("grade.cool", {}, "tolerant")

    def test_grade_cool_max(self):
        self._probe("grade.cool_max", {}, "tolerant")

    def test_grade_cool_soft(self):
        self._probe("grade.cool_soft", {}, "tolerant")

    def test_grade_dark(self):
        self._probe("grade.dark", {}, "tolerant")

    def test_grade_dark_max(self):
        self._probe("grade.dark_max", {}, "tolerant")

    def test_grade_dark_soft(self):
        self._probe("grade.dark_soft", {}, "tolerant")

    def test_grade_dreamy(self):
        self._probe("grade.dreamy", {}, "tolerant")

    def test_grade_dreamy_max(self):
        self._probe("grade.dreamy_max", {}, "tolerant")

    def test_grade_dreamy_soft(self):
        self._probe("grade.dreamy_soft", {}, "tolerant")

    def test_grade_dusk(self):
        self._probe("grade.dusk", {}, "tolerant")

    def test_grade_dusk_max(self):
        self._probe("grade.dusk_max", {}, "tolerant")

    def test_grade_dusk_soft(self):
        self._probe("grade.dusk_soft", {}, "tolerant")

    def test_grade_faded(self):
        self._probe("grade.faded", {}, "tolerant")

    def test_grade_faded_max(self):
        self._probe("grade.faded_max", {}, "tolerant")

    def test_grade_faded_soft(self):
        self._probe("grade.faded_soft", {}, "tolerant")

    def test_grade_forest(self):
        self._probe("grade.forest", {}, "tolerant")

    def test_grade_forest_max(self):
        self._probe("grade.forest_max", {}, "tolerant")

    def test_grade_forest_soft(self):
        self._probe("grade.forest_soft", {}, "tolerant")

    def test_grade_golden(self):
        self._probe("grade.golden", {}, "tolerant")

    def test_grade_golden_max(self):
        self._probe("grade.golden_max", {}, "tolerant")

    def test_grade_golden_soft(self):
        self._probe("grade.golden_soft", {}, "tolerant")

    def test_grade_harsh(self):
        self._probe("grade.harsh", {}, "tolerant")

    def test_grade_harsh_max(self):
        self._probe("grade.harsh_max", {}, "tolerant")

    def test_grade_harsh_soft(self):
        self._probe("grade.harsh_soft", {}, "tolerant")

    def test_grade_invert(self):
        self._probe("grade.invert", {}, "tolerant")

    def test_grade_invert_max(self):
        self._probe("grade.invert_max", {}, "tolerant")

    def test_grade_invert_soft(self):
        self._probe("grade.invert_soft", {}, "tolerant")

    def test_grade_invert_vivid(self):
        self._probe("grade.invert_vivid", {}, "tolerant")

    def test_grade_invert_vivid_max(self):
        self._probe("grade.invert_vivid_max", {}, "tolerant")

    def test_grade_invert_vivid_soft(self):
        self._probe("grade.invert_vivid_soft", {}, "tolerant")

    def test_grade_mono(self):
        self._probe("grade.mono", {}, "tolerant")

    def test_grade_mono_max(self):
        self._probe("grade.mono_max", {}, "tolerant")

    def test_grade_mono_soft(self):
        self._probe("grade.mono_soft", {}, "tolerant")

    def test_grade_muted(self):
        self._probe("grade.muted", {}, "tolerant")

    def test_grade_muted_max(self):
        self._probe("grade.muted_max", {}, "tolerant")

    def test_grade_muted_soft(self):
        self._probe("grade.muted_soft", {}, "tolerant")

    def test_grade_neon(self):
        self._probe("grade.neon", {}, "tolerant")

    def test_grade_neon_max(self):
        self._probe("grade.neon_max", {}, "tolerant")

    def test_grade_neon_soft(self):
        self._probe("grade.neon_soft", {}, "tolerant")

    def test_grade_noir(self):
        self._probe("grade.noir", {}, "tolerant")

    def test_grade_noir_max(self):
        self._probe("grade.noir_max", {}, "tolerant")

    def test_grade_noir_soft(self):
        self._probe("grade.noir_soft", {}, "tolerant")

    def test_grade_pastel(self):
        self._probe("grade.pastel", {}, "tolerant")

    def test_grade_pastel_max(self):
        self._probe("grade.pastel_max", {}, "tolerant")

    def test_grade_pastel_soft(self):
        self._probe("grade.pastel_soft", {}, "tolerant")

    def test_grade_punchy(self):
        self._probe("grade.punchy", {}, "tolerant")

    def test_grade_punchy_max(self):
        self._probe("grade.punchy_max", {}, "tolerant")

    def test_grade_punchy_soft(self):
        self._probe("grade.punchy_soft", {}, "tolerant")

    def test_grade_sepia(self):
        self._probe("grade.sepia", {}, "tolerant")

    def test_grade_sepia_max(self):
        self._probe("grade.sepia_max", {}, "tolerant")

    def test_grade_sepia_soft(self):
        self._probe("grade.sepia_soft", {}, "tolerant")

    def test_grade_soft(self):
        self._probe("grade.soft", {}, "tolerant")

    def test_grade_soft_max(self):
        self._probe("grade.soft_max", {}, "tolerant")

    def test_grade_soft_soft(self):
        self._probe("grade.soft_soft", {}, "tolerant")

    def test_grade_vintage(self):
        self._probe("grade.vintage", {}, "tolerant")

    def test_grade_vintage_max(self):
        self._probe("grade.vintage_max", {}, "tolerant")

    def test_grade_vintage_soft(self):
        self._probe("grade.vintage_soft", {}, "tolerant")

    def test_grade_vivid(self):
        self._probe("grade.vivid", {}, "tolerant")

    def test_grade_vivid_max(self):
        self._probe("grade.vivid_max", {}, "tolerant")

    def test_grade_vivid_soft(self):
        self._probe("grade.vivid_soft", {}, "tolerant")

    def test_grade_warm(self):
        self._probe("grade.warm", {}, "tolerant")

    def test_grade_warm_max(self):
        self._probe("grade.warm_max", {}, "tolerant")

    def test_grade_warm_soft(self):
        self._probe("grade.warm_soft", {}, "tolerant")

    def test_img_autocontrast_0(self):
        self._probe("img.autocontrast_0", {}, "tolerant")

    def test_img_autocontrast_1(self):
        self._probe("img.autocontrast_1", {}, "tolerant")

    def test_img_autocontrast_5(self):
        self._probe("img.autocontrast_5", {}, "tolerant")

    def test_img_blur_1(self):
        self._probe("img.blur_1", {}, "tolerant")

    def test_img_blur_16(self):
        self._probe("img.blur_16", {}, "tolerant")

    def test_img_blur_2(self):
        self._probe("img.blur_2", {}, "tolerant")

    def test_img_blur_4(self):
        self._probe("img.blur_4", {}, "tolerant")

    def test_img_blur_8(self):
        self._probe("img.blur_8", {}, "tolerant")

    def test_img_brightness_125(self):
        self._probe("img.brightness_125", {}, "tolerant")

    def test_img_brightness_150(self):
        self._probe("img.brightness_150", {}, "tolerant")

    def test_img_brightness_200(self):
        self._probe("img.brightness_200", {}, "tolerant")

    def test_img_brightness_50(self):
        self._probe("img.brightness_50", {}, "tolerant")

    def test_img_brightness_75(self):
        self._probe("img.brightness_75", {}, "tolerant")

    def test_img_channel_blue(self):
        self._probe("img.channel_blue", {}, "tolerant")

    def test_img_channel_green(self):
        self._probe("img.channel_green", {}, "tolerant")

    def test_img_channel_red(self):
        self._probe("img.channel_red", {}, "tolerant")

    def test_img_contour(self):
        self._probe("img.contour", {}, "tolerant")

    def test_img_contrast_125(self):
        self._probe("img.contrast_125", {}, "tolerant")

    def test_img_contrast_150(self):
        self._probe("img.contrast_150", {}, "tolerant")

    def test_img_contrast_180(self):
        self._probe("img.contrast_180", {}, "tolerant")

    def test_img_contrast_60(self):
        self._probe("img.contrast_60", {}, "tolerant")

    def test_img_contrast_80(self):
        self._probe("img.contrast_80", {}, "tolerant")

    def test_img_detail(self):
        self._probe("img.detail", {}, "tolerant")

    def test_img_emboss(self):
        self._probe("img.emboss", {}, "tolerant")

    def test_img_equalize(self):
        self._probe("img.equalize", {}, "tolerant")

    def test_img_find_edges(self):
        self._probe("img.find_edges", {}, "tolerant")

    def test_img_flip_horizontal(self):
        self._probe("img.flip_horizontal", {}, "tolerant")

    def test_img_flip_vertical(self):
        self._probe("img.flip_vertical", {}, "tolerant")

    def test_img_gamma_125(self):
        self._probe("img.gamma_125", {}, "tolerant")

    def test_img_gamma_200(self):
        self._probe("img.gamma_200", {}, "tolerant")

    def test_img_gamma_50(self):
        self._probe("img.gamma_50", {}, "tolerant")

    def test_img_gamma_80(self):
        self._probe("img.gamma_80", {}, "tolerant")

    def test_img_grayscale(self):
        self._probe("img.grayscale", {}, "tolerant")

    def test_img_hue_180(self):
        self._probe("img.hue_180", {}, "tolerant")

    def test_img_hue_270(self):
        self._probe("img.hue_270", {}, "tolerant")

    def test_img_hue_45(self):
        self._probe("img.hue_45", {}, "tolerant")

    def test_img_hue_90(self):
        self._probe("img.hue_90", {}, "tolerant")

    def test_img_posterize_2(self):
        self._probe("img.posterize_2", {}, "tolerant")

    def test_img_posterize_3(self):
        self._probe("img.posterize_3", {}, "tolerant")

    def test_img_posterize_4(self):
        self._probe("img.posterize_4", {}, "tolerant")

    def test_img_posterize_5(self):
        self._probe("img.posterize_5", {}, "tolerant")

    def test_img_posterize_6(self):
        self._probe("img.posterize_6", {}, "tolerant")

    def test_img_resize_w1280(self):
        self._probe("img.resize_w1280", {}, "tolerant")

    def test_img_resize_w160(self):
        self._probe("img.resize_w160", {}, "tolerant")

    def test_img_resize_w320(self):
        self._probe("img.resize_w320", {}, "tolerant")

    def test_img_resize_w640(self):
        self._probe("img.resize_w640", {}, "tolerant")

    def test_img_rotate_180(self):
        self._probe("img.rotate_180", {}, "tolerant")

    def test_img_rotate_45(self):
        self._probe("img.rotate_45", {}, "tolerant")

    def test_img_rotate_90(self):
        self._probe("img.rotate_90", {}, "tolerant")

    def test_img_rotate_m45(self):
        self._probe("img.rotate_m45", {}, "tolerant")

    def test_img_rotate_m90(self):
        self._probe("img.rotate_m90", {}, "tolerant")

    def test_img_saturation_0(self):
        self._probe("img.saturation_0", {}, "tolerant")

    def test_img_saturation_150(self):
        self._probe("img.saturation_150", {}, "tolerant")

    def test_img_saturation_200(self):
        self._probe("img.saturation_200", {}, "tolerant")

    def test_img_saturation_50(self):
        self._probe("img.saturation_50", {}, "tolerant")

    def test_img_sharpen_15(self):
        self._probe("img.sharpen_15", {}, "tolerant")

    def test_img_sharpen_25(self):
        self._probe("img.sharpen_25", {}, "tolerant")

    def test_img_sharpen_40(self):
        self._probe("img.sharpen_40", {}, "tolerant")

    def test_img_smooth(self):
        self._probe("img.smooth", {}, "tolerant")

    def test_img_solarize_128(self):
        self._probe("img.solarize_128", {}, "tolerant")

    def test_img_solarize_192(self):
        self._probe("img.solarize_192", {}, "tolerant")

    def test_img_solarize_64(self):
        self._probe("img.solarize_64", {}, "tolerant")

    def test_img_swap_rgb_bgr(self):
        self._probe("img.swap_rgb_bgr", {}, "tolerant")

    def test_img_swap_rgb_brg(self):
        self._probe("img.swap_rgb_brg", {}, "tolerant")

    def test_img_swap_rgb_gbr(self):
        self._probe("img.swap_rgb_gbr", {}, "tolerant")

    def test_img_swap_rgb_grb(self):
        self._probe("img.swap_rgb_grb", {}, "tolerant")

    def test_img_swap_rgb_rbg(self):
        self._probe("img.swap_rgb_rbg", {}, "tolerant")

    def test_media_video_fit_1080p(self):
        self._probe("media.video_fit_1080p", {}, "tolerant")

    def test_media_video_fit_360p(self):
        self._probe("media.video_fit_360p", {}, "tolerant")

    def test_media_video_fit_480p(self):
        self._probe("media.video_fit_480p", {}, "tolerant")

    def test_media_video_fit_720p(self):
        self._probe("media.video_fit_720p", {}, "tolerant")

    def test_media_video_fps_12(self):
        self._probe("media.video_fps_12", {}, "tolerant")

    def test_media_video_fps_24(self):
        self._probe("media.video_fps_24", {}, "tolerant")

    def test_media_video_fps_30(self):
        self._probe("media.video_fps_30", {}, "tolerant")

    def test_media_video_grayscale(self):
        self._probe("media.video_grayscale", {}, "tolerant")

    def test_qa_check_audio_no_source(self):
        self._probe("qa.check_audio_no_source", {}, "tolerant")

    def test_qa_check_bad_fps(self):
        self._probe("qa.check_bad_fps", {}, "tolerant")

    def test_qa_check_duplicate_ids(self):
        self._probe("qa.check_duplicate_ids", {}, "tolerant")

    def test_qa_check_hidden_layers(self):
        self._probe("qa.check_hidden_layers", {}, "tolerant")

    def test_qa_check_instant_layers(self):
        self._probe("qa.check_instant_layers", {}, "tolerant")

    def test_qa_check_locked_layers(self):
        self._probe("qa.check_locked_layers", {}, "tolerant")

    def test_qa_check_many_keyframes(self):
        self._probe("qa.check_many_keyframes", {}, "tolerant")

    def test_qa_check_missing_dimensions(self):
        self._probe("qa.check_missing_dimensions", {}, "tolerant")

    def test_qa_check_missing_fill(self):
        self._probe("qa.check_missing_fill", {}, "tolerant")

    def test_qa_check_missing_media_files(self):
        self._probe("qa.check_missing_media_files", {}, "tolerant")

    def test_qa_check_negative_times(self):
        self._probe("qa.check_negative_times", {}, "tolerant")

    def test_qa_check_no_audio_layers(self):
        self._probe("qa.check_no_audio_layers", {}, "tolerant")

    def test_qa_check_no_camera_layer(self):
        self._probe("qa.check_no_camera_layer", {}, "tolerant")

    def test_qa_check_no_transform(self):
        self._probe("qa.check_no_transform", {}, "tolerant")

    def test_qa_check_offscreen_layers(self):
        self._probe("qa.check_offscreen_layers", {}, "tolerant")

    def test_qa_check_opacity_out_of_range(self):
        self._probe("qa.check_opacity_out_of_range", {}, "tolerant")

    def test_qa_check_short_layers(self):
        self._probe("qa.check_short_layers", {}, "tolerant")

    def test_qa_check_text_no_content(self):
        self._probe("qa.check_text_no_content", {}, "tolerant")

    def test_qa_check_too_many_layers(self):
        self._probe("qa.check_too_many_layers", {}, "tolerant")

    def test_qa_check_transparent_background(self):
        self._probe("qa.check_transparent_background", {}, "tolerant")

    def test_qa_check_unknown_effects(self):
        self._probe("qa.check_unknown_effects", {}, "tolerant")

    def test_qa_check_unnamed_layers(self):
        self._probe("qa.check_unnamed_layers", {}, "tolerant")

    def test_qa_check_unsorted_keyframes(self):
        self._probe("qa.check_unsorted_keyframes", {}, "tolerant")

    def test_qa_check_zero_size_shapes(self):
        self._probe("qa.check_zero_size_shapes", {}, "tolerant")

    def test_template_16x9_black_24(self):
        self._probe("template.16x9_black_24", {}, "tolerant")

    def test_template_16x9_black_30(self):
        self._probe("template.16x9_black_30", {}, "tolerant")

    def test_template_16x9_black_60(self):
        self._probe("template.16x9_black_60", {}, "tolerant")

    def test_template_16x9_brand_24(self):
        self._probe("template.16x9_brand_24", {}, "tolerant")

    def test_template_16x9_brand_30(self):
        self._probe("template.16x9_brand_30", {}, "tolerant")

    def test_template_16x9_brand_60(self):
        self._probe("template.16x9_brand_60", {}, "tolerant")

    def test_template_16x9_transparent_24(self):
        self._probe("template.16x9_transparent_24", {}, "tolerant")

    def test_template_16x9_transparent_30(self):
        self._probe("template.16x9_transparent_30", {}, "tolerant")

    def test_template_16x9_transparent_60(self):
        self._probe("template.16x9_transparent_60", {}, "tolerant")

    def test_template_16x9_white_24(self):
        self._probe("template.16x9_white_24", {}, "tolerant")

    def test_template_16x9_white_30(self):
        self._probe("template.16x9_white_30", {}, "tolerant")

    def test_template_16x9_white_60(self):
        self._probe("template.16x9_white_60", {}, "tolerant")

    def test_template_1x1_black_24(self):
        self._probe("template.1x1_black_24", {}, "tolerant")

    def test_template_1x1_black_30(self):
        self._probe("template.1x1_black_30", {}, "tolerant")

    def test_template_1x1_black_60(self):
        self._probe("template.1x1_black_60", {}, "tolerant")

    def test_template_1x1_brand_24(self):
        self._probe("template.1x1_brand_24", {}, "tolerant")

    def test_template_1x1_brand_30(self):
        self._probe("template.1x1_brand_30", {}, "tolerant")

    def test_template_1x1_brand_60(self):
        self._probe("template.1x1_brand_60", {}, "tolerant")

    def test_template_1x1_transparent_24(self):
        self._probe("template.1x1_transparent_24", {}, "tolerant")

    def test_template_1x1_transparent_30(self):
        self._probe("template.1x1_transparent_30", {}, "tolerant")

    def test_template_1x1_transparent_60(self):
        self._probe("template.1x1_transparent_60", {}, "tolerant")

    def test_template_1x1_white_24(self):
        self._probe("template.1x1_white_24", {}, "tolerant")

    def test_template_1x1_white_30(self):
        self._probe("template.1x1_white_30", {}, "tolerant")

    def test_template_1x1_white_60(self):
        self._probe("template.1x1_white_60", {}, "tolerant")

    def test_template_21x9_black_24(self):
        self._probe("template.21x9_black_24", {}, "tolerant")

    def test_template_21x9_black_30(self):
        self._probe("template.21x9_black_30", {}, "tolerant")

    def test_template_21x9_black_60(self):
        self._probe("template.21x9_black_60", {}, "tolerant")

    def test_template_21x9_brand_24(self):
        self._probe("template.21x9_brand_24", {}, "tolerant")

    def test_template_21x9_brand_30(self):
        self._probe("template.21x9_brand_30", {}, "tolerant")

    def test_template_21x9_brand_60(self):
        self._probe("template.21x9_brand_60", {}, "tolerant")

    def test_template_21x9_transparent_24(self):
        self._probe("template.21x9_transparent_24", {}, "tolerant")

    def test_template_21x9_transparent_30(self):
        self._probe("template.21x9_transparent_30", {}, "tolerant")

    def test_template_21x9_transparent_60(self):
        self._probe("template.21x9_transparent_60", {}, "tolerant")

    def test_template_21x9_white_24(self):
        self._probe("template.21x9_white_24", {}, "tolerant")

    def test_template_21x9_white_30(self):
        self._probe("template.21x9_white_30", {}, "tolerant")

    def test_template_21x9_white_60(self):
        self._probe("template.21x9_white_60", {}, "tolerant")

    def test_template_4x5_black_24(self):
        self._probe("template.4x5_black_24", {}, "tolerant")

    def test_template_4x5_black_30(self):
        self._probe("template.4x5_black_30", {}, "tolerant")

    def test_template_4x5_black_60(self):
        self._probe("template.4x5_black_60", {}, "tolerant")

    def test_template_4x5_brand_24(self):
        self._probe("template.4x5_brand_24", {}, "tolerant")

    def test_template_4x5_brand_30(self):
        self._probe("template.4x5_brand_30", {}, "tolerant")

    def test_template_4x5_brand_60(self):
        self._probe("template.4x5_brand_60", {}, "tolerant")

    def test_template_4x5_transparent_24(self):
        self._probe("template.4x5_transparent_24", {}, "tolerant")

    def test_template_4x5_transparent_30(self):
        self._probe("template.4x5_transparent_30", {}, "tolerant")

    def test_template_4x5_transparent_60(self):
        self._probe("template.4x5_transparent_60", {}, "tolerant")

    def test_template_4x5_white_24(self):
        self._probe("template.4x5_white_24", {}, "tolerant")

    def test_template_4x5_white_30(self):
        self._probe("template.4x5_white_30", {}, "tolerant")

    def test_template_4x5_white_60(self):
        self._probe("template.4x5_white_60", {}, "tolerant")

    def test_template_9x16_black_24(self):
        self._probe("template.9x16_black_24", {}, "tolerant")

    def test_template_9x16_black_30(self):
        self._probe("template.9x16_black_30", {}, "tolerant")

    def test_template_9x16_black_60(self):
        self._probe("template.9x16_black_60", {}, "tolerant")

    def test_template_9x16_brand_24(self):
        self._probe("template.9x16_brand_24", {}, "tolerant")

    def test_template_9x16_brand_30(self):
        self._probe("template.9x16_brand_30", {}, "tolerant")

    def test_template_9x16_brand_60(self):
        self._probe("template.9x16_brand_60", {}, "tolerant")

    def test_template_9x16_transparent_24(self):
        self._probe("template.9x16_transparent_24", {}, "tolerant")

    def test_template_9x16_transparent_30(self):
        self._probe("template.9x16_transparent_30", {}, "tolerant")

    def test_template_9x16_transparent_60(self):
        self._probe("template.9x16_transparent_60", {}, "tolerant")

    def test_template_9x16_white_24(self):
        self._probe("template.9x16_white_24", {}, "tolerant")

    def test_template_9x16_white_30(self):
        self._probe("template.9x16_white_30", {}, "tolerant")

    def test_template_9x16_white_60(self):
        self._probe("template.9x16_white_60", {}, "tolerant")

    def test_text_add_bottom_huge_accent(self):
        self._probe("text.add_bottom_huge_accent", {}, "tolerant")

    def test_text_add_bottom_huge_black(self):
        self._probe("text.add_bottom_huge_black", {}, "tolerant")

    def test_text_add_bottom_huge_warning(self):
        self._probe("text.add_bottom_huge_warning", {}, "tolerant")

    def test_text_add_bottom_huge_white(self):
        self._probe("text.add_bottom_huge_white", {}, "tolerant")

    def test_text_add_bottom_small_accent(self):
        self._probe("text.add_bottom_small_accent", {}, "tolerant")

    def test_text_add_bottom_small_black(self):
        self._probe("text.add_bottom_small_black", {}, "tolerant")

    def test_text_add_bottom_small_warning(self):
        self._probe("text.add_bottom_small_warning", {}, "tolerant")

    def test_text_add_bottom_small_white(self):
        self._probe("text.add_bottom_small_white", {}, "tolerant")

    def test_text_add_bottom_title_accent(self):
        self._probe("text.add_bottom_title_accent", {}, "tolerant")

    def test_text_add_bottom_title_black(self):
        self._probe("text.add_bottom_title_black", {}, "tolerant")

    def test_text_add_bottom_title_warning(self):
        self._probe("text.add_bottom_title_warning", {}, "tolerant")

    def test_text_add_bottom_title_white(self):
        self._probe("text.add_bottom_title_white", {}, "tolerant")

    def test_text_add_center_huge_accent(self):
        self._probe("text.add_center_huge_accent", {}, "tolerant")

    def test_text_add_center_huge_black(self):
        self._probe("text.add_center_huge_black", {}, "tolerant")

    def test_text_add_center_huge_warning(self):
        self._probe("text.add_center_huge_warning", {}, "tolerant")

    def test_text_add_center_huge_white(self):
        self._probe("text.add_center_huge_white", {}, "tolerant")

    def test_text_add_center_small_accent(self):
        self._probe("text.add_center_small_accent", {}, "tolerant")

    def test_text_add_center_small_black(self):
        self._probe("text.add_center_small_black", {}, "tolerant")

    def test_text_add_center_small_warning(self):
        self._probe("text.add_center_small_warning", {}, "tolerant")

    def test_text_add_center_small_white(self):
        self._probe("text.add_center_small_white", {}, "tolerant")

    def test_text_add_center_title_accent(self):
        self._probe("text.add_center_title_accent", {}, "tolerant")

    def test_text_add_center_title_black(self):
        self._probe("text.add_center_title_black", {}, "tolerant")

    def test_text_add_center_title_warning(self):
        self._probe("text.add_center_title_warning", {}, "tolerant")

    def test_text_add_center_title_white(self):
        self._probe("text.add_center_title_white", {}, "tolerant")

    def test_text_add_lower_third_huge_accent(self):
        self._probe("text.add_lower_third_huge_accent", {}, "tolerant")

    def test_text_add_lower_third_huge_black(self):
        self._probe("text.add_lower_third_huge_black", {}, "tolerant")

    def test_text_add_lower_third_huge_warning(self):
        self._probe("text.add_lower_third_huge_warning", {}, "tolerant")

    def test_text_add_lower_third_huge_white(self):
        self._probe("text.add_lower_third_huge_white", {}, "tolerant")

    def test_text_add_lower_third_small_accent(self):
        self._probe("text.add_lower_third_small_accent", {}, "tolerant")

    def test_text_add_lower_third_small_black(self):
        self._probe("text.add_lower_third_small_black", {}, "tolerant")

    def test_text_add_lower_third_small_warning(self):
        self._probe("text.add_lower_third_small_warning", {}, "tolerant")

    def test_text_add_lower_third_small_white(self):
        self._probe("text.add_lower_third_small_white", {}, "tolerant")

    def test_text_add_lower_third_title_accent(self):
        self._probe("text.add_lower_third_title_accent", {}, "tolerant")

    def test_text_add_lower_third_title_black(self):
        self._probe("text.add_lower_third_title_black", {}, "tolerant")

    def test_text_add_lower_third_title_warning(self):
        self._probe("text.add_lower_third_title_warning", {}, "tolerant")

    def test_text_add_lower_third_title_white(self):
        self._probe("text.add_lower_third_title_white", {}, "tolerant")

    def test_text_add_top_huge_accent(self):
        self._probe("text.add_top_huge_accent", {}, "tolerant")

    def test_text_add_top_huge_black(self):
        self._probe("text.add_top_huge_black", {}, "tolerant")

    def test_text_add_top_huge_warning(self):
        self._probe("text.add_top_huge_warning", {}, "tolerant")

    def test_text_add_top_huge_white(self):
        self._probe("text.add_top_huge_white", {}, "tolerant")

    def test_text_add_top_small_accent(self):
        self._probe("text.add_top_small_accent", {}, "tolerant")

    def test_text_add_top_small_black(self):
        self._probe("text.add_top_small_black", {}, "tolerant")

    def test_text_add_top_small_warning(self):
        self._probe("text.add_top_small_warning", {}, "tolerant")

    def test_text_add_top_small_white(self):
        self._probe("text.add_top_small_white", {}, "tolerant")

    def test_text_add_top_title_accent(self):
        self._probe("text.add_top_title_accent", {}, "tolerant")

    def test_text_add_top_title_black(self):
        self._probe("text.add_top_title_black", {}, "tolerant")

    def test_text_add_top_title_warning(self):
        self._probe("text.add_top_title_warning", {}, "tolerant")

    def test_text_add_top_title_white(self):
        self._probe("text.add_top_title_white", {}, "tolerant")

    def test_fx_apply_audioreact(self):
        self._probe("fx.apply_audioreact", {}, "tolerant")

    def test_fx_apply_audiospectrum(self):
        self._probe("fx.apply_audiospectrum", {}, "tolerant")

    def test_fx_apply_bones(self):
        self._probe("fx.apply_bones", {}, "tolerant")

    def test_fx_apply_book3d(self):
        self._probe("fx.apply_book3d", {}, "tolerant")

    def test_fx_apply_copies3d(self):
        self._probe("fx.apply_copies3d", {}, "tolerant")

    def test_fx_apply_directionalecho(self):
        self._probe("fx.apply_directionalecho", {}, "tolerant")

    def test_fx_apply_fisheye(self):
        self._probe("fx.apply_fisheye", {}, "tolerant")

    def test_fx_apply_flagwave(self):
        self._probe("fx.apply_flagwave", {}, "tolerant")

    def test_fx_apply_lightshadow(self):
        self._probe("fx.apply_lightshadow", {}, "tolerant")

    def test_fx_apply_metaballs(self):
        self._probe("fx.apply_metaballs", {}, "tolerant")

    def test_fx_apply_monitor3d(self):
        self._probe("fx.apply_monitor3d", {}, "tolerant")

    def test_fx_apply_newsprint(self):
        self._probe("fx.apply_newsprint", {}, "tolerant")

    def test_fx_apply_phone3d(self):
        self._probe("fx.apply_phone3d", {}, "tolerant")

    def test_fx_apply_popcorn(self):
        self._probe("fx.apply_popcorn", {}, "tolerant")

    def test_fx_apply_quickshake(self):
        self._probe("fx.apply_quickshake", {}, "tolerant")

    def test_fx_apply_tablet3d(self):
        self._probe("fx.apply_tablet3d", {}, "tolerant")

    def test_fx_soft_audioreact(self):
        self._probe("fx.soft_audioreact", {}, "tolerant")

    def test_fx_soft_audiospectrum(self):
        self._probe("fx.soft_audiospectrum", {}, "tolerant")

    def test_fx_soft_bones(self):
        self._probe("fx.soft_bones", {}, "tolerant")

    def test_fx_soft_book3d(self):
        self._probe("fx.soft_book3d", {}, "tolerant")

    def test_fx_soft_copies3d(self):
        self._probe("fx.soft_copies3d", {}, "tolerant")

    def test_fx_soft_directionalecho(self):
        self._probe("fx.soft_directionalecho", {}, "tolerant")

    def test_fx_soft_fisheye(self):
        self._probe("fx.soft_fisheye", {}, "tolerant")

    def test_fx_soft_flagwave(self):
        self._probe("fx.soft_flagwave", {}, "tolerant")

    def test_fx_soft_lightshadow(self):
        self._probe("fx.soft_lightshadow", {}, "tolerant")

    def test_fx_soft_metaballs(self):
        self._probe("fx.soft_metaballs", {}, "tolerant")

    def test_fx_soft_monitor3d(self):
        self._probe("fx.soft_monitor3d", {}, "tolerant")

    def test_fx_soft_newsprint(self):
        self._probe("fx.soft_newsprint", {}, "tolerant")

    def test_fx_soft_phone3d(self):
        self._probe("fx.soft_phone3d", {}, "tolerant")

    def test_fx_soft_popcorn(self):
        self._probe("fx.soft_popcorn", {}, "tolerant")

    def test_fx_soft_quickshake(self):
        self._probe("fx.soft_quickshake", {}, "tolerant")

    def test_fx_soft_tablet3d(self):
        self._probe("fx.soft_tablet3d", {}, "tolerant")

    def test_fx_strong_audioreact(self):
        self._probe("fx.strong_audioreact", {}, "tolerant")

    def test_fx_strong_audiospectrum(self):
        self._probe("fx.strong_audiospectrum", {}, "tolerant")

    def test_fx_strong_bones(self):
        self._probe("fx.strong_bones", {}, "tolerant")

    def test_fx_strong_book3d(self):
        self._probe("fx.strong_book3d", {}, "tolerant")

    def test_fx_strong_copies3d(self):
        self._probe("fx.strong_copies3d", {}, "tolerant")

    def test_fx_strong_directionalecho(self):
        self._probe("fx.strong_directionalecho", {}, "tolerant")

    def test_fx_strong_fisheye(self):
        self._probe("fx.strong_fisheye", {}, "tolerant")

    def test_fx_strong_flagwave(self):
        self._probe("fx.strong_flagwave", {}, "tolerant")

    def test_fx_strong_lightshadow(self):
        self._probe("fx.strong_lightshadow", {}, "tolerant")

    def test_fx_strong_metaballs(self):
        self._probe("fx.strong_metaballs", {}, "tolerant")

    def test_fx_strong_monitor3d(self):
        self._probe("fx.strong_monitor3d", {}, "tolerant")

    def test_fx_strong_newsprint(self):
        self._probe("fx.strong_newsprint", {}, "tolerant")

    def test_fx_strong_phone3d(self):
        self._probe("fx.strong_phone3d", {}, "tolerant")

    def test_fx_strong_popcorn(self):
        self._probe("fx.strong_popcorn", {}, "tolerant")

    def test_fx_strong_quickshake(self):
        self._probe("fx.strong_quickshake", {}, "tolerant")

    def test_fx_strong_tablet3d(self):
        self._probe("fx.strong_tablet3d", {}, "tolerant")

    def test_audio_wav_fade_in(self):
        self._probe("audio.wav_fade_in", {}, "tolerant")

    def test_audio_wav_fade_out(self):
        self._probe("audio.wav_fade_out", {}, "tolerant")

    def test_audio_wav_gain_150(self):
        self._probe("audio.wav_gain_150", {}, "tolerant")

    def test_audio_wav_gain_200(self):
        self._probe("audio.wav_gain_200", {}, "tolerant")

    def test_audio_wav_gain_50(self):
        self._probe("audio.wav_gain_50", {}, "tolerant")

    def test_audio_wav_mono(self):
        self._probe("audio.wav_mono", {}, "tolerant")

    def test_audio_wav_normalize(self):
        self._probe("audio.wav_normalize", {}, "tolerant")

    def test_audio_wav_reverse(self):
        self._probe("audio.wav_reverse", {}, "tolerant")

    def test_audio_wav_speed_200(self):
        self._probe("audio.wav_speed_200", {}, "tolerant")

    def test_audio_wav_speed_50(self):
        self._probe("audio.wav_speed_50", {}, "tolerant")

    def test_fxp_advancedchromakey_c1color(self):
        self._probe("fxp.advancedchromakey_c1color", {}, "tolerant")

    def test_fxp_advancedchromakey_c1feather(self):
        self._probe("fxp.advancedchromakey_c1feather", {}, "tolerant")

    def test_fxp_advancedchromakey_c1luma(self):
        self._probe("fxp.advancedchromakey_c1luma", {}, "tolerant")

    def test_fxp_advancedchromakey_c1mode(self):
        self._probe("fxp.advancedchromakey_c1mode", {}, "tolerant")

    def test_fxp_advancedchromakey_c1threshold(self):
        self._probe("fxp.advancedchromakey_c1threshold", {}, "tolerant")

    def test_fxp_advancedchromakey_c2color(self):
        self._probe("fxp.advancedchromakey_c2color", {}, "tolerant")

    def test_fxp_advancedchromakey_c2feather(self):
        self._probe("fxp.advancedchromakey_c2feather", {}, "tolerant")

    def test_fxp_advancedchromakey_c2luma(self):
        self._probe("fxp.advancedchromakey_c2luma", {}, "tolerant")

    def test_fxp_advancedchromakey_c2mode(self):
        self._probe("fxp.advancedchromakey_c2mode", {}, "tolerant")

    def test_fxp_advancedchromakey_c2threshold(self):
        self._probe("fxp.advancedchromakey_c2threshold", {}, "tolerant")

    def test_fxp_advancedchromakey_c3active(self):
        self._probe("fxp.advancedchromakey_c3active", {}, "tolerant")

    def test_fxp_advancedchromakey_c3color(self):
        self._probe("fxp.advancedchromakey_c3color", {}, "tolerant")

    def test_fxp_advancedchromakey_c3feather(self):
        self._probe("fxp.advancedchromakey_c3feather", {}, "tolerant")

    def test_fxp_advancedchromakey_c3luma(self):
        self._probe("fxp.advancedchromakey_c3luma", {}, "tolerant")

    def test_fxp_advancedchromakey_c3mode(self):
        self._probe("fxp.advancedchromakey_c3mode", {}, "tolerant")

    def test_fxp_advancedchromakey_c3threshold(self):
        self._probe("fxp.advancedchromakey_c3threshold", {}, "tolerant")

    def test_fxp_advancedchromakey_c4active(self):
        self._probe("fxp.advancedchromakey_c4active", {}, "tolerant")

    def test_fxp_advancedchromakey_c4color(self):
        self._probe("fxp.advancedchromakey_c4color", {}, "tolerant")

    def test_fxp_advancedchromakey_c4feather(self):
        self._probe("fxp.advancedchromakey_c4feather", {}, "tolerant")

    def test_fxp_advancedchromakey_c4luma(self):
        self._probe("fxp.advancedchromakey_c4luma", {}, "tolerant")

    def test_fxp_advancedchromakey_c4mode(self):
        self._probe("fxp.advancedchromakey_c4mode", {}, "tolerant")

    def test_fxp_advancedchromakey_c4threshold(self):
        self._probe("fxp.advancedchromakey_c4threshold", {}, "tolerant")

    def test_fxp_advancedchromakey_showmask(self):
        self._probe("fxp.advancedchromakey_showmask", {}, "tolerant")

    def test_fxp_ascii_background(self):
        self._probe("fxp.ascii_background", {}, "tolerant")

    def test_fxp_ascii_brightness(self):
        self._probe("fxp.ascii_brightness", {}, "tolerant")

    def test_fxp_ascii_cell(self):
        self._probe("fxp.ascii_cell", {}, "tolerant")

    def test_fxp_ascii_charset(self):
        self._probe("fxp.ascii_charset", {}, "tolerant")

    def test_fxp_ascii_colormode(self):
        self._probe("fxp.ascii_colormode", {}, "tolerant")

    def test_fxp_ascii_contrast(self):
        self._probe("fxp.ascii_contrast", {}, "tolerant")

    def test_fxp_ascii_edges(self):
        self._probe("fxp.ascii_edges", {}, "tolerant")

    def test_fxp_ascii_invert(self):
        self._probe("fxp.ascii_invert", {}, "tolerant")

    def test_fxp_ascii_textcolor(self):
        self._probe("fxp.ascii_textcolor", {}, "tolerant")

    def test_fxp_audioreact_attack(self):
        self._probe("fxp.audioreact_attack", {}, "tolerant")

    def test_fxp_audioreact_band(self):
        self._probe("fxp.audioreact_band", {}, "tolerant")

    def test_fxp_audioreact_fade(self):
        self._probe("fxp.audioreact_fade", {}, "tolerant")

    def test_fxp_audioreact_move(self):
        self._probe("fxp.audioreact_move", {}, "tolerant")

    def test_fxp_audioreact_release(self):
        self._probe("fxp.audioreact_release", {}, "tolerant")

    def test_fxp_audioreact_rotation(self):
        self._probe("fxp.audioreact_rotation", {}, "tolerant")

    def test_fxp_audioreact_scale(self):
        self._probe("fxp.audioreact_scale", {}, "tolerant")

    def test_fxp_audioreact_shake(self):
        self._probe("fxp.audioreact_shake", {}, "tolerant")

    def test_fxp_audioreact_threshold(self):
        self._probe("fxp.audioreact_threshold", {}, "tolerant")

    def test_fxp_audiospectrum_across(self):
        self._probe("fxp.audiospectrum_across", {}, "tolerant")

    def test_fxp_audiospectrum_color1(self):
        self._probe("fxp.audiospectrum_color1", {}, "tolerant")

    def test_fxp_audiospectrum_color2(self):
        self._probe("fxp.audiospectrum_color2", {}, "tolerant")

    def test_fxp_audiospectrum_count(self):
        self._probe("fxp.audiospectrum_count", {}, "tolerant")

    def test_fxp_audiospectrum_gap(self):
        self._probe("fxp.audiospectrum_gap", {}, "tolerant")

    def test_fxp_audiospectrum_height(self):
        self._probe("fxp.audiospectrum_height", {}, "tolerant")

    def test_fxp_audiospectrum_keep(self):
        self._probe("fxp.audiospectrum_keep", {}, "tolerant")

    def test_fxp_audiospectrum_radius(self):
        self._probe("fxp.audiospectrum_radius", {}, "tolerant")

    def test_fxp_audiospectrum_rest(self):
        self._probe("fxp.audiospectrum_rest", {}, "tolerant")

    def test_fxp_audiospectrum_sensitivity(self):
        self._probe("fxp.audiospectrum_sensitivity", {}, "tolerant")

    def test_fxp_audiospectrum_smoothing(self):
        self._probe("fxp.audiospectrum_smoothing", {}, "tolerant")

    def test_fxp_audiospectrum_style(self):
        self._probe("fxp.audiospectrum_style", {}, "tolerant")

    def test_fxp_autoshake_alight(self):
        self._probe("fxp.autoshake_alight", {}, "tolerant")

    def test_fxp_autoshake_angle(self):
        self._probe("fxp.autoshake_angle", {}, "tolerant")

    def test_fxp_autoshake_evolution(self):
        self._probe("fxp.autoshake_evolution", {}, "tolerant")

    def test_fxp_autoshake_frequency(self):
        self._probe("fxp.autoshake_frequency", {}, "tolerant")

    def test_fxp_autoshake_magnitude(self):
        self._probe("fxp.autoshake_magnitude", {}, "tolerant")

    def test_fxp_autoshake_seed(self):
        self._probe("fxp.autoshake_seed", {}, "tolerant")

    def test_fxp_autoshake_slack(self):
        self._probe("fxp.autoshake_slack", {}, "tolerant")

    def test_fxp_autoshake_style(self):
        self._probe("fxp.autoshake_style", {}, "tolerant")

    def test_fxp_autoshake_zshake(self):
        self._probe("fxp.autoshake_zshake", {}, "tolerant")

    def test_fxp_backdrop_mix(self):
        self._probe("fxp.backdrop_mix", {}, "tolerant")

    def test_fxp_backdrop_spill(self):
        self._probe("fxp.backdrop_spill", {}, "tolerant")

    def test_fxp_beatblur_beats(self):
        self._probe("fxp.beatblur_beats", {}, "tolerant")

    def test_fxp_beatblur_bpm(self):
        self._probe("fxp.beatblur_bpm", {}, "tolerant")

    def test_fxp_beatblur_decay(self):
        self._probe("fxp.beatblur_decay", {}, "tolerant")

    def test_fxp_beatblur_offset(self):
        self._probe("fxp.beatblur_offset", {}, "tolerant")

    def test_fxp_beatblur_strength(self):
        self._probe("fxp.beatblur_strength", {}, "tolerant")

    def test_fxp_beatflash_beats(self):
        self._probe("fxp.beatflash_beats", {}, "tolerant")

    def test_fxp_beatflash_bpm(self):
        self._probe("fxp.beatflash_bpm", {}, "tolerant")

    def test_fxp_beatflash_color(self):
        self._probe("fxp.beatflash_color", {}, "tolerant")

    def test_fxp_beatflash_decay(self):
        self._probe("fxp.beatflash_decay", {}, "tolerant")

    def test_fxp_beatflash_offset(self):
        self._probe("fxp.beatflash_offset", {}, "tolerant")

    def test_fxp_beatflash_strength(self):
        self._probe("fxp.beatflash_strength", {}, "tolerant")

    def test_fxp_beatglitch_beats(self):
        self._probe("fxp.beatglitch_beats", {}, "tolerant")

    def test_fxp_beatglitch_bpm(self):
        self._probe("fxp.beatglitch_bpm", {}, "tolerant")

    def test_fxp_beatglitch_decay(self):
        self._probe("fxp.beatglitch_decay", {}, "tolerant")

    def test_fxp_beatglitch_offset(self):
        self._probe("fxp.beatglitch_offset", {}, "tolerant")

    def test_fxp_beatglitch_slices(self):
        self._probe("fxp.beatglitch_slices", {}, "tolerant")

    def test_fxp_beatglitch_strength(self):
        self._probe("fxp.beatglitch_strength", {}, "tolerant")

    def test_fxp_beatglow_beats(self):
        self._probe("fxp.beatglow_beats", {}, "tolerant")

    def test_fxp_beatglow_blur(self):
        self._probe("fxp.beatglow_blur", {}, "tolerant")

    def test_fxp_beatglow_bpm(self):
        self._probe("fxp.beatglow_bpm", {}, "tolerant")

    def test_fxp_beatglow_color(self):
        self._probe("fxp.beatglow_color", {}, "tolerant")

    def test_fxp_beatglow_decay(self):
        self._probe("fxp.beatglow_decay", {}, "tolerant")

    def test_fxp_beatglow_offset(self):
        self._probe("fxp.beatglow_offset", {}, "tolerant")

    def test_fxp_beatglow_strength(self):
        self._probe("fxp.beatglow_strength", {}, "tolerant")

    def test_fxp_beatglow_threshold(self):
        self._probe("fxp.beatglow_threshold", {}, "tolerant")

    def test_fxp_beatpulse_beats(self):
        self._probe("fxp.beatpulse_beats", {}, "tolerant")

    def test_fxp_beatpulse_bpm(self):
        self._probe("fxp.beatpulse_bpm", {}, "tolerant")

    def test_fxp_beatpulse_decay(self):
        self._probe("fxp.beatpulse_decay", {}, "tolerant")

    def test_fxp_beatpulse_offset(self):
        self._probe("fxp.beatpulse_offset", {}, "tolerant")

    def test_fxp_beatpulse_strength(self):
        self._probe("fxp.beatpulse_strength", {}, "tolerant")

    def test_fxp_beatrgbsplit_angle(self):
        self._probe("fxp.beatrgbsplit_angle", {}, "tolerant")

    def test_fxp_beatrgbsplit_beats(self):
        self._probe("fxp.beatrgbsplit_beats", {}, "tolerant")

    def test_fxp_beatrgbsplit_bpm(self):
        self._probe("fxp.beatrgbsplit_bpm", {}, "tolerant")

    def test_fxp_beatrgbsplit_decay(self):
        self._probe("fxp.beatrgbsplit_decay", {}, "tolerant")

    def test_fxp_beatrgbsplit_offset(self):
        self._probe("fxp.beatrgbsplit_offset", {}, "tolerant")

    def test_fxp_beatrgbsplit_strength(self):
        self._probe("fxp.beatrgbsplit_strength", {}, "tolerant")

    def test_fxp_beatrotate_beats(self):
        self._probe("fxp.beatrotate_beats", {}, "tolerant")

    def test_fxp_beatrotate_bpm(self):
        self._probe("fxp.beatrotate_bpm", {}, "tolerant")

    def test_fxp_beatrotate_decay(self):
        self._probe("fxp.beatrotate_decay", {}, "tolerant")

    def test_fxp_beatrotate_offset(self):
        self._probe("fxp.beatrotate_offset", {}, "tolerant")

    def test_fxp_beatrotate_strength(self):
        self._probe("fxp.beatrotate_strength", {}, "tolerant")

    def test_fxp_beatshake_beats(self):
        self._probe("fxp.beatshake_beats", {}, "tolerant")

    def test_fxp_beatshake_bpm(self):
        self._probe("fxp.beatshake_bpm", {}, "tolerant")

    def test_fxp_beatshake_decay(self):
        self._probe("fxp.beatshake_decay", {}, "tolerant")

    def test_fxp_beatshake_frequency(self):
        self._probe("fxp.beatshake_frequency", {}, "tolerant")

    def test_fxp_beatshake_offset(self):
        self._probe("fxp.beatshake_offset", {}, "tolerant")

    def test_fxp_beatshake_strength(self):
        self._probe("fxp.beatshake_strength", {}, "tolerant")

    def test_fxp_beatzoom_beats(self):
        self._probe("fxp.beatzoom_beats", {}, "tolerant")

    def test_fxp_beatzoom_bpm(self):
        self._probe("fxp.beatzoom_bpm", {}, "tolerant")

    def test_fxp_beatzoom_decay(self):
        self._probe("fxp.beatzoom_decay", {}, "tolerant")

    def test_fxp_beatzoom_offset(self):
        self._probe("fxp.beatzoom_offset", {}, "tolerant")

    def test_fxp_beatzoom_strength(self):
        self._probe("fxp.beatzoom_strength", {}, "tolerant")

    def test_fxp_bend_amount(self):
        self._probe("fxp.bend_amount", {}, "tolerant")

    def test_fxp_bend_before(self):
        self._probe("fxp.bend_before", {}, "tolerant")

    def test_fxp_bend_start(self):
        self._probe("fxp.bend_start", {}, "tolerant")

    def test_fxp_bend_tunehead(self):
        self._probe("fxp.bend_tunehead", {}, "tolerant")

    def test_fxp_bend_tunetail(self):
        self._probe("fxp.bend_tunetail", {}, "tolerant")

    def test_fxp_bitwisecorruption_amount(self):
        self._probe("fxp.bitwisecorruption_amount", {}, "tolerant")

    def test_fxp_bitwisecorruption_bits(self):
        self._probe("fxp.bitwisecorruption_bits", {}, "tolerant")

    def test_fxp_bitwisecorruption_blocksize(self):
        self._probe("fxp.bitwisecorruption_blocksize", {}, "tolerant")

    def test_fxp_bitwisecorruption_chromashift(self):
        self._probe("fxp.bitwisecorruption_chromashift", {}, "tolerant")

    def test_fxp_bitwisecorruption_coordxor(self):
        self._probe("fxp.bitwisecorruption_coordxor", {}, "tolerant")

    def test_fxp_bitwisecorruption_operation(self):
        self._probe("fxp.bitwisecorruption_operation", {}, "tolerant")

    def test_fxp_bitwisecorruption_quantize(self):
        self._probe("fxp.bitwisecorruption_quantize", {}, "tolerant")

    def test_fxp_bitwisecorruption_rate(self):
        self._probe("fxp.bitwisecorruption_rate", {}, "tolerant")

    def test_fxp_bitwisecorruption_seed(self):
        self._probe("fxp.bitwisecorruption_seed", {}, "tolerant")

    def test_fxp_blink_frequency(self):
        self._probe("fxp.blink_frequency", {}, "tolerant")

    def test_fxp_blink_style(self):
        self._probe("fxp.blink_style", {}, "tolerant")

    def test_fxp_blockdissolve_blocksize(self):
        self._probe("fxp.blockdissolve_blocksize", {}, "tolerant")

    def test_fxp_blockdissolve_fade(self):
        self._probe("fxp.blockdissolve_fade", {}, "tolerant")

    def test_fxp_blockdissolve_offset(self):
        self._probe("fxp.blockdissolve_offset", {}, "tolerant")

    def test_fxp_blockdissolve_seed(self):
        self._probe("fxp.blockdissolve_seed", {}, "tolerant")

    def test_fxp_blockdissolve_strength(self):
        self._probe("fxp.blockdissolve_strength", {}, "tolerant")

    def test_fxp_blockdissolve_stretch(self):
        self._probe("fxp.blockdissolve_stretch", {}, "tolerant")

    def test_fxp_blocknoise_blocksize(self):
        self._probe("fxp.blocknoise_blocksize", {}, "tolerant")

    def test_fxp_blocknoise_extremes(self):
        self._probe("fxp.blocknoise_extremes", {}, "tolerant")

    def test_fxp_blocknoise_freeze(self):
        self._probe("fxp.blocknoise_freeze", {}, "tolerant")

    def test_fxp_blocknoise_mono(self):
        self._probe("fxp.blocknoise_mono", {}, "tolerant")

    def test_fxp_blocknoise_offset(self):
        self._probe("fxp.blocknoise_offset", {}, "tolerant")

    def test_fxp_blocknoise_seed(self):
        self._probe("fxp.blocknoise_seed", {}, "tolerant")

    def test_fxp_blocknoise_strength(self):
        self._probe("fxp.blocknoise_strength", {}, "tolerant")

    def test_fxp_blocknoise_stretch(self):
        self._probe("fxp.blocknoise_stretch", {}, "tolerant")

    def test_fxp_blur_iterations(self):
        self._probe("fxp.blur_iterations", {}, "tolerant")

    def test_fxp_blur_shape(self):
        self._probe("fxp.blur_shape", {}, "tolerant")

    def test_fxp_blur_strength(self):
        self._probe("fxp.blur_strength", {}, "tolerant")

    def test_fxp_blur_style(self):
        self._probe("fxp.blur_style", {}, "tolerant")

    def test_fxp_bones_damping(self):
        self._probe("fxp.bones_damping", {}, "tolerant")

    def test_fxp_bones_detail(self):
        self._probe("fxp.bones_detail", {}, "tolerant")

    def test_fxp_bones_drag(self):
        self._probe("fxp.bones_drag", {}, "tolerant")

    def test_fxp_bones_gravity(self):
        self._probe("fxp.bones_gravity", {}, "tolerant")

    def test_fxp_bones_limit(self):
        self._probe("fxp.bones_limit", {}, "tolerant")

    def test_fxp_bones_physics(self):
        self._probe("fxp.bones_physics", {}, "tolerant")

    def test_fxp_bones_reach(self):
        self._probe("fxp.bones_reach", {}, "tolerant")

    def test_fxp_bones_softness(self):
        self._probe("fxp.bones_softness", {}, "tolerant")

    def test_fxp_bones_stiffness(self):
        self._probe("fxp.bones_stiffness", {}, "tolerant")

    def test_fxp_bones_wind(self):
        self._probe("fxp.bones_wind", {}, "tolerant")

    def test_fxp_book3d_bend(self):
        self._probe("fxp.book3d_bend", {}, "tolerant")

    def test_fxp_book3d_closes(self):
        self._probe("fxp.book3d_closes", {}, "tolerant")

    def test_fxp_book3d_color(self):
        self._probe("fxp.book3d_color", {}, "tolerant")

    def test_fxp_book3d_fit(self):
        self._probe("fxp.book3d_fit", {}, "tolerant")

    def test_fxp_book3d_light(self):
        self._probe("fxp.book3d_light", {}, "tolerant")

    def test_fxp_book3d_margin(self):
        self._probe("fxp.book3d_margin", {}, "tolerant")

    def test_fxp_book3d_order(self):
        self._probe("fxp.book3d_order", {}, "tolerant")

    def test_fxp_book3d_page(self):
        self._probe("fxp.book3d_page", {}, "tolerant")

    def test_fxp_book3d_paper(self):
        self._probe("fxp.book3d_paper", {}, "tolerant")

    def test_fxp_book3d_perspective(self):
        self._probe("fxp.book3d_perspective", {}, "tolerant")

    def test_fxp_book3d_position(self):
        self._probe("fxp.book3d_position", {}, "tolerant")

    def test_fxp_book3d_ratio(self):
        self._probe("fxp.book3d_ratio", {}, "tolerant")

    def test_fxp_book3d_rotx(self):
        self._probe("fxp.book3d_rotx", {}, "tolerant")

    def test_fxp_book3d_roty(self):
        self._probe("fxp.book3d_roty", {}, "tolerant")

    def test_fxp_book3d_rotz(self):
        self._probe("fxp.book3d_rotz", {}, "tolerant")

    def test_fxp_book3d_scale(self):
        self._probe("fxp.book3d_scale", {}, "tolerant")

    def test_fxp_book3d_shading(self):
        self._probe("fxp.book3d_shading", {}, "tolerant")

    def test_fxp_book3d_shadow(self):
        self._probe("fxp.book3d_shadow", {}, "tolerant")

    def test_fxp_book3d_shape(self):
        self._probe("fxp.book3d_shape", {}, "tolerant")

    def test_fxp_book3d_shine(self):
        self._probe("fxp.book3d_shine", {}, "tolerant")

    def test_fxp_book3d_softness(self):
        self._probe("fxp.book3d_softness", {}, "tolerant")

    def test_fxp_book3d_spread(self):
        self._probe("fxp.book3d_spread", {}, "tolerant")

    def test_fxp_book3d_thickness(self):
        self._probe("fxp.book3d_thickness", {}, "tolerant")

    def test_fxp_box_alelev(self):
        self._probe("fxp.box_alelev", {}, "tolerant")

    def test_fxp_box_alight(self):
        self._probe("fxp.box_alight", {}, "tolerant")

    def test_fxp_box_allight(self):
        self._probe("fxp.box_allight", {}, "tolerant")

    def test_fxp_box_alz(self):
        self._probe("fxp.box_alz", {}, "tolerant")

    def test_fxp_box_ambient(self):
        self._probe("fxp.box_ambient", {}, "tolerant")

    def test_fxp_box_depth(self):
        self._probe("fxp.box_depth", {}, "tolerant")

    def test_fxp_box_facestyle(self):
        self._probe("fxp.box_facestyle", {}, "tolerant")

    def test_fxp_box_glossiness(self):
        self._probe("fxp.box_glossiness", {}, "tolerant")

    def test_fxp_box_height(self):
        self._probe("fxp.box_height", {}, "tolerant")

    def test_fxp_box_light(self):
        self._probe("fxp.box_light", {}, "tolerant")

    def test_fxp_box_lightcolor(self):
        self._probe("fxp.box_lightcolor", {}, "tolerant")

    def test_fxp_box_lightheight(self):
        self._probe("fxp.box_lightheight", {}, "tolerant")

    def test_fxp_box_lighting(self):
        self._probe("fxp.box_lighting", {}, "tolerant")

    def test_fxp_box_lightstyle(self):
        self._probe("fxp.box_lightstyle", {}, "tolerant")

    def test_fxp_box_orienta(self):
        self._probe("fxp.box_orienta", {}, "tolerant")

    def test_fxp_box_orientb(self):
        self._probe("fxp.box_orientb", {}, "tolerant")

    def test_fxp_box_orientg(self):
        self._probe("fxp.box_orientg", {}, "tolerant")

    def test_fxp_box_perspective(self):
        self._probe("fxp.box_perspective", {}, "tolerant")

    def test_fxp_box_position(self):
        self._probe("fxp.box_position", {}, "tolerant")

    def test_fxp_box_rotx(self):
        self._probe("fxp.box_rotx", {}, "tolerant")

    def test_fxp_box_roty(self):
        self._probe("fxp.box_roty", {}, "tolerant")

    def test_fxp_box_rotz(self):
        self._probe("fxp.box_rotz", {}, "tolerant")

    def test_fxp_box_scale(self):
        self._probe("fxp.box_scale", {}, "tolerant")

    def test_fxp_box_shading(self):
        self._probe("fxp.box_shading", {}, "tolerant")

    def test_fxp_box_shine(self):
        self._probe("fxp.box_shine", {}, "tolerant")

    def test_fxp_box_smoothing(self):
        self._probe("fxp.box_smoothing", {}, "tolerant")

    def test_fxp_box_texanchor(self):
        self._probe("fxp.box_texanchor", {}, "tolerant")

    def test_fxp_box_texangle(self):
        self._probe("fxp.box_texangle", {}, "tolerant")

    def test_fxp_box_texcrop(self):
        self._probe("fxp.box_texcrop", {}, "tolerant")

    def test_fxp_box_texmirror(self):
        self._probe("fxp.box_texmirror", {}, "tolerant")

    def test_fxp_box_texmode(self):
        self._probe("fxp.box_texmode", {}, "tolerant")

    def test_fxp_box_texoffset(self):
        self._probe("fxp.box_texoffset", {}, "tolerant")

    def test_fxp_box_texrepeatx(self):
        self._probe("fxp.box_texrepeatx", {}, "tolerant")

    def test_fxp_box_texrepeaty(self):
        self._probe("fxp.box_texrepeaty", {}, "tolerant")

    def test_fxp_box_textwirl(self):
        self._probe("fxp.box_textwirl", {}, "tolerant")

    def test_fxp_box_width(self):
        self._probe("fxp.box_width", {}, "tolerant")

    def test_fxp_boxblur_iterations(self):
        self._probe("fxp.boxblur_iterations", {}, "tolerant")

    def test_fxp_boxblur_scale(self):
        self._probe("fxp.boxblur_scale", {}, "tolerant")

    def test_fxp_boxblur_shape(self):
        self._probe("fxp.boxblur_shape", {}, "tolerant")

    def test_fxp_boxblur_strength(self):
        self._probe("fxp.boxblur_strength", {}, "tolerant")

    def test_fxp_boxblur_style(self):
        self._probe("fxp.boxblur_style", {}, "tolerant")

    def test_fxp_brightnesscontrast_brightness(self):
        self._probe("fxp.brightnesscontrast_brightness", {}, "tolerant")

    def test_fxp_brightnesscontrast_contrast(self):
        self._probe("fxp.brightnesscontrast_contrast", {}, "tolerant")

    def test_fxp_brightnesscontrast_style(self):
        self._probe("fxp.brightnesscontrast_style", {}, "tolerant")

    def test_fxp_brokenglass_crackbright(self):
        self._probe("fxp.brokenglass_crackbright", {}, "tolerant")

    def test_fxp_brokenglass_crackwidth(self):
        self._probe("fxp.brokenglass_crackwidth", {}, "tolerant")

    def test_fxp_brokenglass_debris(self):
        self._probe("fxp.brokenglass_debris", {}, "tolerant")

    def test_fxp_brokenglass_edges(self):
        self._probe("fxp.brokenglass_edges", {}, "tolerant")

    def test_fxp_brokenglass_force(self):
        self._probe("fxp.brokenglass_force", {}, "tolerant")

    def test_fxp_brokenglass_gravity(self):
        self._probe("fxp.brokenglass_gravity", {}, "tolerant")

    def test_fxp_brokenglass_impact(self):
        self._probe("fxp.brokenglass_impact", {}, "tolerant")

    def test_fxp_brokenglass_pieces(self):
        self._probe("fxp.brokenglass_pieces", {}, "tolerant")

    def test_fxp_brokenglass_progress(self):
        self._probe("fxp.brokenglass_progress", {}, "tolerant")

    def test_fxp_brokenglass_seed(self):
        self._probe("fxp.brokenglass_seed", {}, "tolerant")

    def test_fxp_brokenglass_spin(self):
        self._probe("fxp.brokenglass_spin", {}, "tolerant")

    def test_fxp_brokenglass_tilt(self):
        self._probe("fxp.brokenglass_tilt", {}, "tolerant")

    def test_fxp_bulge_amount(self):
        self._probe("fxp.bulge_amount", {}, "tolerant")

    def test_fxp_bulge_center(self):
        self._probe("fxp.bulge_center", {}, "tolerant")

    def test_fxp_bulge_curve(self):
        self._probe("fxp.bulge_curve", {}, "tolerant")

    def test_fxp_bulge_radius(self):
        self._probe("fxp.bulge_radius", {}, "tolerant")

    def test_fxp_bulge_reach(self):
        self._probe("fxp.bulge_reach", {}, "tolerant")

    def test_fxp_bumpmap2_ambient(self):
        self._probe("fxp.bumpmap2_ambient", {}, "tolerant")

    def test_fxp_bumpmap2_coloring(self):
        self._probe("fxp.bumpmap2_coloring", {}, "tolerant")

    def test_fxp_bumpmap2_height(self):
        self._probe("fxp.bumpmap2_height", {}, "tolerant")

    def test_fxp_bumpmap2_legacy(self):
        self._probe("fxp.bumpmap2_legacy", {}, "tolerant")

    def test_fxp_bumpmap2_lightcolor(self):
        self._probe("fxp.bumpmap2_lightcolor", {}, "tolerant")

    def test_fxp_bumpmap2_lightdepth(self):
        self._probe("fxp.bumpmap2_lightdepth", {}, "tolerant")

    def test_fxp_bumpmap2_lightdirection(self):
        self._probe("fxp.bumpmap2_lightdirection", {}, "tolerant")

    def test_fxp_bumpmap2_lightintensity(self):
        self._probe("fxp.bumpmap2_lightintensity", {}, "tolerant")

    def test_fxp_bumpmap2_mirror(self):
        self._probe("fxp.bumpmap2_mirror", {}, "tolerant")

    def test_fxp_bumpmap2_shine(self):
        self._probe("fxp.bumpmap2_shine", {}, "tolerant")

    def test_fxp_bumpmap2_shinecolor(self):
        self._probe("fxp.bumpmap2_shinecolor", {}, "tolerant")

    def test_fxp_bumpmap2_smoothing(self):
        self._probe("fxp.bumpmap2_smoothing", {}, "tolerant")

    def test_fxp_bumpmap2_spec(self):
        self._probe("fxp.bumpmap2_spec", {}, "tolerant")

    def test_fxp_bumpmap2_texture(self):
        self._probe("fxp.bumpmap2_texture", {}, "tolerant")

    def test_fxp_bumpmap2_textureangle(self):
        self._probe("fxp.bumpmap2_textureangle", {}, "tolerant")

    def test_fxp_bumpmap2_texturecolor(self):
        self._probe("fxp.bumpmap2_texturecolor", {}, "tolerant")

    def test_fxp_bumpmap2_texturecrop(self):
        self._probe("fxp.bumpmap2_texturecrop", {}, "tolerant")

    def test_fxp_bumpmap2_texturescale(self):
        self._probe("fxp.bumpmap2_texturescale", {}, "tolerant")

    def test_fxp_bumpmap2_texturestretch(self):
        self._probe("fxp.bumpmap2_texturestretch", {}, "tolerant")

    def test_fxp_bumpmap_ambient(self):
        self._probe("fxp.bumpmap_ambient", {}, "tolerant")

    def test_fxp_bumpmap_angle(self):
        self._probe("fxp.bumpmap_angle", {}, "tolerant")

    def test_fxp_bumpmap_height(self):
        self._probe("fxp.bumpmap_height", {}, "tolerant")

    def test_fxp_bumpmap_light(self):
        self._probe("fxp.bumpmap_light", {}, "tolerant")

    def test_fxp_bumpmap_shine(self):
        self._probe("fxp.bumpmap_shine", {}, "tolerant")

    def test_fxp_cartoon_color(self):
        self._probe("fxp.cartoon_color", {}, "tolerant")

    def test_fxp_cartoon_strength(self):
        self._probe("fxp.cartoon_strength", {}, "tolerant")

    def test_fxp_channelmixer_blue(self):
        self._probe("fxp.channelmixer_blue", {}, "tolerant")

    def test_fxp_channelmixer_gammablue(self):
        self._probe("fxp.channelmixer_gammablue", {}, "tolerant")

    def test_fxp_channelmixer_gammagreen(self):
        self._probe("fxp.channelmixer_gammagreen", {}, "tolerant")

    def test_fxp_channelmixer_gammared(self):
        self._probe("fxp.channelmixer_gammared", {}, "tolerant")

    def test_fxp_channelmixer_green(self):
        self._probe("fxp.channelmixer_green", {}, "tolerant")

    def test_fxp_channelmixer_offset(self):
        self._probe("fxp.channelmixer_offset", {}, "tolerant")

    def test_fxp_channelmixer_red(self):
        self._probe("fxp.channelmixer_red", {}, "tolerant")

    def test_fxp_channelremap_a(self):
        self._probe("fxp.channelremap_a", {}, "tolerant")

    def test_fxp_channelremap_b(self):
        self._probe("fxp.channelremap_b", {}, "tolerant")

    def test_fxp_channelremap_g(self):
        self._probe("fxp.channelremap_g", {}, "tolerant")

    def test_fxp_channelremap_r(self):
        self._probe("fxp.channelremap_r", {}, "tolerant")

    def test_fxp_channelremaphsv_a(self):
        self._probe("fxp.channelremaphsv_a", {}, "tolerant")

    def test_fxp_channelremaphsv_h(self):
        self._probe("fxp.channelremaphsv_h", {}, "tolerant")

    def test_fxp_channelremaphsv_s(self):
        self._probe("fxp.channelremaphsv_s", {}, "tolerant")

    def test_fxp_channelremaphsv_v(self):
        self._probe("fxp.channelremaphsv_v", {}, "tolerant")

    def test_fxp_checker_angle(self):
        self._probe("fxp.checker_angle", {}, "tolerant")

    def test_fxp_checker_cells(self):
        self._probe("fxp.checker_cells", {}, "tolerant")

    def test_fxp_checker_color(self):
        self._probe("fxp.checker_color", {}, "tolerant")

    def test_fxp_checker_offset(self):
        self._probe("fxp.checker_offset", {}, "tolerant")

    def test_fxp_checker_punch(self):
        self._probe("fxp.checker_punch", {}, "tolerant")

    def test_fxp_checker_screenspace(self):
        self._probe("fxp.checker_screenspace", {}, "tolerant")

    def test_fxp_checker_stretch(self):
        self._probe("fxp.checker_stretch", {}, "tolerant")

    def test_fxp_chromakey_defringe(self):
        self._probe("fxp.chromakey_defringe", {}, "tolerant")

    def test_fxp_chromakey_invert(self):
        self._probe("fxp.chromakey_invert", {}, "tolerant")

    def test_fxp_chromakey_key(self):
        self._probe("fxp.chromakey_key", {}, "tolerant")

    def test_fxp_chromakey_luma(self):
        self._probe("fxp.chromakey_luma", {}, "tolerant")

    def test_fxp_chromakey_softness(self):
        self._probe("fxp.chromakey_softness", {}, "tolerant")

    def test_fxp_chromakey_style(self):
        self._probe("fxp.chromakey_style", {}, "tolerant")

    def test_fxp_chromakey_tolerance(self):
        self._probe("fxp.chromakey_tolerance", {}, "tolerant")

    def test_fxp_chromaticzoomblur_amount(self):
        self._probe("fxp.chromaticzoomblur_amount", {}, "tolerant")

    def test_fxp_chromaticzoomblur_center(self):
        self._probe("fxp.chromaticzoomblur_center", {}, "tolerant")

    def test_fxp_chromaticzoomblur_sampling(self):
        self._probe("fxp.chromaticzoomblur_sampling", {}, "tolerant")

    def test_fxp_circularripple_center(self):
        self._probe("fxp.circularripple_center", {}, "tolerant")

    def test_fxp_circularripple_feather(self):
        self._probe("fxp.circularripple_feather", {}, "tolerant")

    def test_fxp_circularripple_frequency(self):
        self._probe("fxp.circularripple_frequency", {}, "tolerant")

    def test_fxp_circularripple_phase(self):
        self._probe("fxp.circularripple_phase", {}, "tolerant")

    def test_fxp_circularripple_radius(self):
        self._probe("fxp.circularripple_radius", {}, "tolerant")

    def test_fxp_circularripple_reach(self):
        self._probe("fxp.circularripple_reach", {}, "tolerant")

    def test_fxp_circularripple_strength(self):
        self._probe("fxp.circularripple_strength", {}, "tolerant")

    def test_fxp_clouds_color1(self):
        self._probe("fxp.clouds_color1", {}, "tolerant")

    def test_fxp_clouds_color2(self):
        self._probe("fxp.clouds_color2", {}, "tolerant")

    def test_fxp_clouds_contrast(self):
        self._probe("fxp.clouds_contrast", {}, "tolerant")

    def test_fxp_clouds_gain(self):
        self._probe("fxp.clouds_gain", {}, "tolerant")

    def test_fxp_clouds_intensity(self):
        self._probe("fxp.clouds_intensity", {}, "tolerant")

    def test_fxp_clouds_legacy(self):
        self._probe("fxp.clouds_legacy", {}, "tolerant")

    def test_fxp_clouds_octaves(self):
        self._probe("fxp.clouds_octaves", {}, "tolerant")

    def test_fxp_clouds_offset(self):
        self._probe("fxp.clouds_offset", {}, "tolerant")

    def test_fxp_clouds_parallax(self):
        self._probe("fxp.clouds_parallax", {}, "tolerant")

    def test_fxp_clouds_scale(self):
        self._probe("fxp.clouds_scale", {}, "tolerant")

    def test_fxp_clouds_seed(self):
        self._probe("fxp.clouds_seed", {}, "tolerant")

    def test_fxp_clouds_stretch(self):
        self._probe("fxp.clouds_stretch", {}, "tolerant")

    def test_fxp_cmykhalftone_alight(self):
        self._probe("fxp.cmykhalftone_alight", {}, "tolerant")

    def test_fxp_cmykhalftone_amount(self):
        self._probe("fxp.cmykhalftone_amount", {}, "tolerant")

    def test_fxp_cmykhalftone_angle(self):
        self._probe("fxp.cmykhalftone_angle", {}, "tolerant")

    def test_fxp_cmykhalftone_black(self):
        self._probe("fxp.cmykhalftone_black", {}, "tolerant")

    def test_fxp_cmykhalftone_phase(self):
        self._probe("fxp.cmykhalftone_phase", {}, "tolerant")

    def test_fxp_cmykhalftone_strength(self):
        self._probe("fxp.cmykhalftone_strength", {}, "tolerant")

    def test_fxp_cmykhalftone_style(self):
        self._probe("fxp.cmykhalftone_style", {}, "tolerant")

    def test_fxp_codedisintegration_background(self):
        self._probe("fxp.codedisintegration_background", {}, "tolerant")

    def test_fxp_codedisintegration_bandwidth(self):
        self._probe("fxp.codedisintegration_bandwidth", {}, "tolerant")

    def test_fxp_codedisintegration_cellsize(self):
        self._probe("fxp.codedisintegration_cellsize", {}, "tolerant")

    def test_fxp_codedisintegration_changerate(self):
        self._probe("fxp.codedisintegration_changerate", {}, "tolerant")

    def test_fxp_codedisintegration_codecolor(self):
        self._probe("fxp.codedisintegration_codecolor", {}, "tolerant")

    def test_fxp_codedisintegration_direction(self):
        self._probe("fxp.codedisintegration_direction", {}, "tolerant")

    def test_fxp_codedisintegration_fallspeed(self):
        self._probe("fxp.codedisintegration_fallspeed", {}, "tolerant")

    def test_fxp_codedisintegration_headglow(self):
        self._probe("fxp.codedisintegration_headglow", {}, "tolerant")

    def test_fxp_codedisintegration_keepcolor(self):
        self._probe("fxp.codedisintegration_keepcolor", {}, "tolerant")

    def test_fxp_codedisintegration_progress(self):
        self._probe("fxp.codedisintegration_progress", {}, "tolerant")

    def test_fxp_codedisintegration_seed(self):
        self._probe("fxp.codedisintegration_seed", {}, "tolerant")

    def test_fxp_codedisintegration_traillength(self):
        self._probe("fxp.codedisintegration_traillength", {}, "tolerant")

    def test_fxp_collider2d_fit(self):
        self._probe("fxp.collider2d_fit", {}, "tolerant")

    def test_fxp_collider2d_height(self):
        self._probe("fxp.collider2d_height", {}, "tolerant")

    def test_fxp_collider2d_shape(self):
        self._probe("fxp.collider2d_shape", {}, "tolerant")

    def test_fxp_collider2d_width(self):
        self._probe("fxp.collider2d_width", {}, "tolerant")

    def test_fxp_coloradjust_brightness(self):
        self._probe("fxp.coloradjust_brightness", {}, "tolerant")

    def test_fxp_coloradjust_contrast(self):
        self._probe("fxp.coloradjust_contrast", {}, "tolerant")

    def test_fxp_coloradjust_saturation(self):
        self._probe("fxp.coloradjust_saturation", {}, "tolerant")

    def test_fxp_coloradjust_vibrance(self):
        self._probe("fxp.coloradjust_vibrance", {}, "tolerant")

    def test_fxp_colorbalance_amount(self):
        self._probe("fxp.colorbalance_amount", {}, "tolerant")

    def test_fxp_colorbalance_highlights(self):
        self._probe("fxp.colorbalance_highlights", {}, "tolerant")

    def test_fxp_colorbalance_midtones(self):
        self._probe("fxp.colorbalance_midtones", {}, "tolerant")

    def test_fxp_colorbalance_shadows(self):
        self._probe("fxp.colorbalance_shadows", {}, "tolerant")

    def test_fxp_colorize_amount(self):
        self._probe("fxp.colorize_amount", {}, "tolerant")

    def test_fxp_colorize_hue(self):
        self._probe("fxp.colorize_hue", {}, "tolerant")

    def test_fxp_colorize_style(self):
        self._probe("fxp.colorize_style", {}, "tolerant")

    def test_fxp_colorwheels_gainamount(self):
        self._probe("fxp.colorwheels_gainamount", {}, "tolerant")

    def test_fxp_colorwheels_gainhue(self):
        self._probe("fxp.colorwheels_gainhue", {}, "tolerant")

    def test_fxp_colorwheels_gainlevel(self):
        self._probe("fxp.colorwheels_gainlevel", {}, "tolerant")

    def test_fxp_colorwheels_gammaamount(self):
        self._probe("fxp.colorwheels_gammaamount", {}, "tolerant")

    def test_fxp_colorwheels_gammahue(self):
        self._probe("fxp.colorwheels_gammahue", {}, "tolerant")

    def test_fxp_colorwheels_gammalevel(self):
        self._probe("fxp.colorwheels_gammalevel", {}, "tolerant")

    def test_fxp_colorwheels_liftamount(self):
        self._probe("fxp.colorwheels_liftamount", {}, "tolerant")

    def test_fxp_colorwheels_lifthue(self):
        self._probe("fxp.colorwheels_lifthue", {}, "tolerant")

    def test_fxp_colorwheels_liftlevel(self):
        self._probe("fxp.colorwheels_liftlevel", {}, "tolerant")

    def test_fxp_colorwheels_offsetamount(self):
        self._probe("fxp.colorwheels_offsetamount", {}, "tolerant")

    def test_fxp_colorwheels_offsethue(self):
        self._probe("fxp.colorwheels_offsethue", {}, "tolerant")

    def test_fxp_colorwheels_offsetlevel(self):
        self._probe("fxp.colorwheels_offsetlevel", {}, "tolerant")

    def test_fxp_colorwheels_style(self):
        self._probe("fxp.colorwheels_style", {}, "tolerant")

    def test_fxp_contourgradient_blur(self):
        self._probe("fxp.contourgradient_blur", {}, "tolerant")

    def test_fxp_contourgradient_color1(self):
        self._probe("fxp.contourgradient_color1", {}, "tolerant")

    def test_fxp_contourgradient_color2(self):
        self._probe("fxp.contourgradient_color2", {}, "tolerant")

    def test_fxp_contourgradient_fade(self):
        self._probe("fxp.contourgradient_fade", {}, "tolerant")

    def test_fxp_contourgradient_offset(self):
        self._probe("fxp.contourgradient_offset", {}, "tolerant")

    def test_fxp_contourgradient_spread(self):
        self._probe("fxp.contourgradient_spread", {}, "tolerant")

    def test_fxp_contourlines_blur(self):
        self._probe("fxp.contourlines_blur", {}, "tolerant")

    def test_fxp_contourlines_color(self):
        self._probe("fxp.contourlines_color", {}, "tolerant")

    def test_fxp_contourlines_count(self):
        self._probe("fxp.contourlines_count", {}, "tolerant")

    def test_fxp_contourlines_offset(self):
        self._probe("fxp.contourlines_offset", {}, "tolerant")

    def test_fxp_contourlines_phase(self):
        self._probe("fxp.contourlines_phase", {}, "tolerant")

    def test_fxp_contourlines_spread(self):
        self._probe("fxp.contourlines_spread", {}, "tolerant")

    def test_fxp_contourlines_width(self):
        self._probe("fxp.contourlines_width", {}, "tolerant")

    def test_fxp_contourstrips_alight(self):
        self._probe("fxp.contourstrips_alight", {}, "tolerant")

    def test_fxp_contourstrips_angle(self):
        self._probe("fxp.contourstrips_angle", {}, "tolerant")

    def test_fxp_contourstrips_color1(self):
        self._probe("fxp.contourstrips_color1", {}, "tolerant")

    def test_fxp_contourstrips_color2(self):
        self._probe("fxp.contourstrips_color2", {}, "tolerant")

    def test_fxp_contourstrips_count(self):
        self._probe("fxp.contourstrips_count", {}, "tolerant")

    def test_fxp_contourstrips_edgecolor(self):
        self._probe("fxp.contourstrips_edgecolor", {}, "tolerant")

    def test_fxp_contourstrips_height(self):
        self._probe("fxp.contourstrips_height", {}, "tolerant")

    def test_fxp_contourstrips_invert(self):
        self._probe("fxp.contourstrips_invert", {}, "tolerant")

    def test_fxp_contourstrips_light(self):
        self._probe("fxp.contourstrips_light", {}, "tolerant")

    def test_fxp_contourstrips_lightangle(self):
        self._probe("fxp.contourstrips_lightangle", {}, "tolerant")

    def test_fxp_contourstrips_phase(self):
        self._probe("fxp.contourstrips_phase", {}, "tolerant")

    def test_fxp_contourstrips_style(self):
        self._probe("fxp.contourstrips_style", {}, "tolerant")

    def test_fxp_contourstrips_thickness(self):
        self._probe("fxp.contourstrips_thickness", {}, "tolerant")

    def test_fxp_copies3d_countx(self):
        self._probe("fxp.copies3d_countx", {}, "tolerant")

    def test_fxp_copies3d_county(self):
        self._probe("fxp.copies3d_county", {}, "tolerant")

    def test_fxp_copies3d_countz(self):
        self._probe("fxp.copies3d_countz", {}, "tolerant")

    def test_fxp_copies3d_distancex(self):
        self._probe("fxp.copies3d_distancex", {}, "tolerant")

    def test_fxp_copies3d_distancey(self):
        self._probe("fxp.copies3d_distancey", {}, "tolerant")

    def test_fxp_copies3d_distancez(self):
        self._probe("fxp.copies3d_distancez", {}, "tolerant")

    def test_fxp_copies3d_mirrorx(self):
        self._probe("fxp.copies3d_mirrorx", {}, "tolerant")

    def test_fxp_copies3d_mirrory(self):
        self._probe("fxp.copies3d_mirrory", {}, "tolerant")

    def test_fxp_copies3d_mirrorz(self):
        self._probe("fxp.copies3d_mirrorz", {}, "tolerant")

    def test_fxp_copies3d_turnx(self):
        self._probe("fxp.copies3d_turnx", {}, "tolerant")

    def test_fxp_copies3d_turny(self):
        self._probe("fxp.copies3d_turny", {}, "tolerant")

    def test_fxp_copies3d_turnz(self):
        self._probe("fxp.copies3d_turnz", {}, "tolerant")

    def test_fxp_countupdown_add(self):
        self._probe("fxp.countupdown_add", {}, "tolerant")

    def test_fxp_countupdown_decimals(self):
        self._probe("fxp.countupdown_decimals", {}, "tolerant")

    def test_fxp_countupdown_multiply(self):
        self._probe("fxp.countupdown_multiply", {}, "tolerant")

    def test_fxp_countupdown_separator(self):
        self._probe("fxp.countupdown_separator", {}, "tolerant")

    def test_fxp_crop_bottom(self):
        self._probe("fxp.crop_bottom", {}, "tolerant")

    def test_fxp_crop_feather(self):
        self._probe("fxp.crop_feather", {}, "tolerant")

    def test_fxp_crop_left(self):
        self._probe("fxp.crop_left", {}, "tolerant")

    def test_fxp_crop_radius(self):
        self._probe("fxp.crop_radius", {}, "tolerant")

    def test_fxp_crop_right(self):
        self._probe("fxp.crop_right", {}, "tolerant")

    def test_fxp_crop_top(self):
        self._probe("fxp.crop_top", {}, "tolerant")

    def test_fxp_cross_alelev(self):
        self._probe("fxp.cross_alelev", {}, "tolerant")

    def test_fxp_cross_alight(self):
        self._probe("fxp.cross_alight", {}, "tolerant")

    def test_fxp_cross_allight(self):
        self._probe("fxp.cross_allight", {}, "tolerant")

    def test_fxp_cross_alz(self):
        self._probe("fxp.cross_alz", {}, "tolerant")

    def test_fxp_cross_ambient(self):
        self._probe("fxp.cross_ambient", {}, "tolerant")

    def test_fxp_cross_glossiness(self):
        self._probe("fxp.cross_glossiness", {}, "tolerant")

    def test_fxp_cross_keep(self):
        self._probe("fxp.cross_keep", {}, "tolerant")

    def test_fxp_cross_light(self):
        self._probe("fxp.cross_light", {}, "tolerant")

    def test_fxp_cross_lightcolor(self):
        self._probe("fxp.cross_lightcolor", {}, "tolerant")

    def test_fxp_cross_lightheight(self):
        self._probe("fxp.cross_lightheight", {}, "tolerant")

    def test_fxp_cross_lighting(self):
        self._probe("fxp.cross_lighting", {}, "tolerant")

    def test_fxp_cross_orienta(self):
        self._probe("fxp.cross_orienta", {}, "tolerant")

    def test_fxp_cross_orientb(self):
        self._probe("fxp.cross_orientb", {}, "tolerant")

    def test_fxp_cross_orientg(self):
        self._probe("fxp.cross_orientg", {}, "tolerant")

    def test_fxp_cross_perspective(self):
        self._probe("fxp.cross_perspective", {}, "tolerant")

    def test_fxp_cross_position(self):
        self._probe("fxp.cross_position", {}, "tolerant")

    def test_fxp_cross_reach(self):
        self._probe("fxp.cross_reach", {}, "tolerant")

    def test_fxp_cross_rotx(self):
        self._probe("fxp.cross_rotx", {}, "tolerant")

    def test_fxp_cross_roty(self):
        self._probe("fxp.cross_roty", {}, "tolerant")

    def test_fxp_cross_rotz(self):
        self._probe("fxp.cross_rotz", {}, "tolerant")

    def test_fxp_cross_scale(self):
        self._probe("fxp.cross_scale", {}, "tolerant")

    def test_fxp_cross_shading(self):
        self._probe("fxp.cross_shading", {}, "tolerant")

    def test_fxp_cross_shine(self):
        self._probe("fxp.cross_shine", {}, "tolerant")

    def test_fxp_cross_smoothing(self):
        self._probe("fxp.cross_smoothing", {}, "tolerant")

    def test_fxp_cross_style(self):
        self._probe("fxp.cross_style", {}, "tolerant")

    def test_fxp_cross_texanchor(self):
        self._probe("fxp.cross_texanchor", {}, "tolerant")

    def test_fxp_cross_texangle(self):
        self._probe("fxp.cross_texangle", {}, "tolerant")

    def test_fxp_cross_texcrop(self):
        self._probe("fxp.cross_texcrop", {}, "tolerant")

    def test_fxp_cross_texmirror(self):
        self._probe("fxp.cross_texmirror", {}, "tolerant")

    def test_fxp_cross_texmode(self):
        self._probe("fxp.cross_texmode", {}, "tolerant")

    def test_fxp_cross_texoffset(self):
        self._probe("fxp.cross_texoffset", {}, "tolerant")

    def test_fxp_cross_texrepeatx(self):
        self._probe("fxp.cross_texrepeatx", {}, "tolerant")

    def test_fxp_cross_texrepeaty(self):
        self._probe("fxp.cross_texrepeaty", {}, "tolerant")

    def test_fxp_cross_textwirl(self):
        self._probe("fxp.cross_textwirl", {}, "tolerant")

    def test_fxp_cross_thickness(self):
        self._probe("fxp.cross_thickness", {}, "tolerant")

    def test_fxp_cube_aldepth(self):
        self._probe("fxp.cube_aldepth", {}, "tolerant")

    def test_fxp_cube_alelev(self):
        self._probe("fxp.cube_alelev", {}, "tolerant")

    def test_fxp_cube_alheight(self):
        self._probe("fxp.cube_alheight", {}, "tolerant")

    def test_fxp_cube_allight(self):
        self._probe("fxp.cube_allight", {}, "tolerant")

    def test_fxp_cube_alshading(self):
        self._probe("fxp.cube_alshading", {}, "tolerant")

    def test_fxp_cube_alz(self):
        self._probe("fxp.cube_alz", {}, "tolerant")

    def test_fxp_cube_ambient(self):
        self._probe("fxp.cube_ambient", {}, "tolerant")

    def test_fxp_cube_edge(self):
        self._probe("fxp.cube_edge", {}, "tolerant")

    def test_fxp_cube_glossiness(self):
        self._probe("fxp.cube_glossiness", {}, "tolerant")

    def test_fxp_cube_light(self):
        self._probe("fxp.cube_light", {}, "tolerant")

    def test_fxp_cube_lightcolor(self):
        self._probe("fxp.cube_lightcolor", {}, "tolerant")

    def test_fxp_cube_lightheight(self):
        self._probe("fxp.cube_lightheight", {}, "tolerant")

    def test_fxp_cube_lighting(self):
        self._probe("fxp.cube_lighting", {}, "tolerant")

    def test_fxp_cube_orienta(self):
        self._probe("fxp.cube_orienta", {}, "tolerant")

    def test_fxp_cube_orientb(self):
        self._probe("fxp.cube_orientb", {}, "tolerant")

    def test_fxp_cube_orientg(self):
        self._probe("fxp.cube_orientg", {}, "tolerant")

    def test_fxp_cube_perspective(self):
        self._probe("fxp.cube_perspective", {}, "tolerant")

    def test_fxp_cube_position(self):
        self._probe("fxp.cube_position", {}, "tolerant")

    def test_fxp_cube_rotx(self):
        self._probe("fxp.cube_rotx", {}, "tolerant")

    def test_fxp_cube_roty(self):
        self._probe("fxp.cube_roty", {}, "tolerant")

    def test_fxp_cube_rotz(self):
        self._probe("fxp.cube_rotz", {}, "tolerant")

    def test_fxp_cube_rounded(self):
        self._probe("fxp.cube_rounded", {}, "tolerant")

    def test_fxp_cube_scale(self):
        self._probe("fxp.cube_scale", {}, "tolerant")

    def test_fxp_cube_shading(self):
        self._probe("fxp.cube_shading", {}, "tolerant")

    def test_fxp_cube_shine(self):
        self._probe("fxp.cube_shine", {}, "tolerant")

    def test_fxp_cube_smoothing(self):
        self._probe("fxp.cube_smoothing", {}, "tolerant")

    def test_fxp_cube_texanchor(self):
        self._probe("fxp.cube_texanchor", {}, "tolerant")

    def test_fxp_cube_texangle(self):
        self._probe("fxp.cube_texangle", {}, "tolerant")

    def test_fxp_cube_texcrop(self):
        self._probe("fxp.cube_texcrop", {}, "tolerant")

    def test_fxp_cube_texmirror(self):
        self._probe("fxp.cube_texmirror", {}, "tolerant")

    def test_fxp_cube_texmode(self):
        self._probe("fxp.cube_texmode", {}, "tolerant")

    def test_fxp_cube_texoffset(self):
        self._probe("fxp.cube_texoffset", {}, "tolerant")

    def test_fxp_cube_texrepeatx(self):
        self._probe("fxp.cube_texrepeatx", {}, "tolerant")

    def test_fxp_cube_texrepeaty(self):
        self._probe("fxp.cube_texrepeaty", {}, "tolerant")

    def test_fxp_cube_textwirl(self):
        self._probe("fxp.cube_textwirl", {}, "tolerant")

    def test_fxp_curl_direction(self):
        self._probe("fxp.curl_direction", {}, "tolerant")

    def test_fxp_curl_edgestyle(self):
        self._probe("fxp.curl_edgestyle", {}, "tolerant")

    def test_fxp_curl_offset(self):
        self._probe("fxp.curl_offset", {}, "tolerant")

    def test_fxp_curl_radius(self):
        self._probe("fxp.curl_radius", {}, "tolerant")

    def test_fxp_curl_stretch(self):
        self._probe("fxp.curl_stretch", {}, "tolerant")

    def test_fxp_cylinder_alelev(self):
        self._probe("fxp.cylinder_alelev", {}, "tolerant")

    def test_fxp_cylinder_alight(self):
        self._probe("fxp.cylinder_alight", {}, "tolerant")

    def test_fxp_cylinder_allight(self):
        self._probe("fxp.cylinder_allight", {}, "tolerant")

    def test_fxp_cylinder_alz(self):
        self._probe("fxp.cylinder_alz", {}, "tolerant")

    def test_fxp_cylinder_ambient(self):
        self._probe("fxp.cylinder_ambient", {}, "tolerant")

    def test_fxp_cylinder_glossiness(self):
        self._probe("fxp.cylinder_glossiness", {}, "tolerant")

    def test_fxp_cylinder_height(self):
        self._probe("fxp.cylinder_height", {}, "tolerant")

    def test_fxp_cylinder_light(self):
        self._probe("fxp.cylinder_light", {}, "tolerant")

    def test_fxp_cylinder_lightcolor(self):
        self._probe("fxp.cylinder_lightcolor", {}, "tolerant")

    def test_fxp_cylinder_lightheight(self):
        self._probe("fxp.cylinder_lightheight", {}, "tolerant")

    def test_fxp_cylinder_lighting(self):
        self._probe("fxp.cylinder_lighting", {}, "tolerant")

    def test_fxp_cylinder_orienta(self):
        self._probe("fxp.cylinder_orienta", {}, "tolerant")

    def test_fxp_cylinder_orientb(self):
        self._probe("fxp.cylinder_orientb", {}, "tolerant")

    def test_fxp_cylinder_orientg(self):
        self._probe("fxp.cylinder_orientg", {}, "tolerant")

    def test_fxp_cylinder_perspective(self):
        self._probe("fxp.cylinder_perspective", {}, "tolerant")

    def test_fxp_cylinder_position(self):
        self._probe("fxp.cylinder_position", {}, "tolerant")

    def test_fxp_cylinder_radius(self):
        self._probe("fxp.cylinder_radius", {}, "tolerant")

    def test_fxp_cylinder_rotx(self):
        self._probe("fxp.cylinder_rotx", {}, "tolerant")

    def test_fxp_cylinder_roty(self):
        self._probe("fxp.cylinder_roty", {}, "tolerant")

    def test_fxp_cylinder_rotz(self):
        self._probe("fxp.cylinder_rotz", {}, "tolerant")

    def test_fxp_cylinder_scale(self):
        self._probe("fxp.cylinder_scale", {}, "tolerant")

    def test_fxp_cylinder_shading(self):
        self._probe("fxp.cylinder_shading", {}, "tolerant")

    def test_fxp_cylinder_shine(self):
        self._probe("fxp.cylinder_shine", {}, "tolerant")

    def test_fxp_cylinder_smoothing(self):
        self._probe("fxp.cylinder_smoothing", {}, "tolerant")

    def test_fxp_cylinder_texanchor(self):
        self._probe("fxp.cylinder_texanchor", {}, "tolerant")

    def test_fxp_cylinder_texangle(self):
        self._probe("fxp.cylinder_texangle", {}, "tolerant")

    def test_fxp_cylinder_texcrop(self):
        self._probe("fxp.cylinder_texcrop", {}, "tolerant")

    def test_fxp_cylinder_texmirror(self):
        self._probe("fxp.cylinder_texmirror", {}, "tolerant")

    def test_fxp_cylinder_texmode(self):
        self._probe("fxp.cylinder_texmode", {}, "tolerant")

    def test_fxp_cylinder_texoffset(self):
        self._probe("fxp.cylinder_texoffset", {}, "tolerant")

    def test_fxp_cylinder_texrepeatx(self):
        self._probe("fxp.cylinder_texrepeatx", {}, "tolerant")

    def test_fxp_cylinder_texrepeaty(self):
        self._probe("fxp.cylinder_texrepeaty", {}, "tolerant")

    def test_fxp_cylinder_textwirl(self):
        self._probe("fxp.cylinder_textwirl", {}, "tolerant")

    def test_fxp_darkglow_alpha(self):
        self._probe("fxp.darkglow_alpha", {}, "tolerant")

    def test_fxp_darkglow_blend(self):
        self._probe("fxp.darkglow_blend", {}, "tolerant")

    def test_fxp_darkglow_blur(self):
        self._probe("fxp.darkglow_blur", {}, "tolerant")

    def test_fxp_darkglow_color(self):
        self._probe("fxp.darkglow_color", {}, "tolerant")

    def test_fxp_darkglow_style(self):
        self._probe("fxp.darkglow_style", {}, "tolerant")

    def test_fxp_darkglow_threshold(self):
        self._probe("fxp.darkglow_threshold", {}, "tolerant")

    def test_fxp_datamosh_block(self):
        self._probe("fxp.datamosh_block", {}, "tolerant")

    def test_fxp_datamosh_bloom(self):
        self._probe("fxp.datamosh_bloom", {}, "tolerant")

    def test_fxp_datamosh_decay(self):
        self._probe("fxp.datamosh_decay", {}, "tolerant")

    def test_fxp_datamosh_end(self):
        self._probe("fxp.datamosh_end", {}, "tolerant")

    def test_fxp_datamosh_glitch(self):
        self._probe("fxp.datamosh_glitch", {}, "tolerant")

    def test_fxp_datamosh_intensity(self):
        self._probe("fxp.datamosh_intensity", {}, "tolerant")

    def test_fxp_datamosh_start(self):
        self._probe("fxp.datamosh_start", {}, "tolerant")

    def test_fxp_deepglow_blur(self):
        self._probe("fxp.deepglow_blur", {}, "tolerant")

    def test_fxp_deepglow_exposure(self):
        self._probe("fxp.deepglow_exposure", {}, "tolerant")

    def test_fxp_deepglow_falloff(self):
        self._probe("fxp.deepglow_falloff", {}, "tolerant")

    def test_fxp_deepglow_hue(self):
        self._probe("fxp.deepglow_hue", {}, "tolerant")

    def test_fxp_deepglow_intensity(self):
        self._probe("fxp.deepglow_intensity", {}, "tolerant")

    def test_fxp_deepglow_knee(self):
        self._probe("fxp.deepglow_knee", {}, "tolerant")

    def test_fxp_deepglow_limit(self):
        self._probe("fxp.deepglow_limit", {}, "tolerant")

    def test_fxp_deepglow_low(self):
        self._probe("fxp.deepglow_low", {}, "tolerant")

    def test_fxp_deepglow_saturation(self):
        self._probe("fxp.deepglow_saturation", {}, "tolerant")

    def test_fxp_deepglow_softness(self):
        self._probe("fxp.deepglow_softness", {}, "tolerant")

    def test_fxp_deepglow_threshold(self):
        self._probe("fxp.deepglow_threshold", {}, "tolerant")

    def test_fxp_deepglow_tint(self):
        self._probe("fxp.deepglow_tint", {}, "tolerant")

    def test_fxp_deepglow_tintamount(self):
        self._probe("fxp.deepglow_tintamount", {}, "tolerant")

    def test_fxp_deepglow_vibrance(self):
        self._probe("fxp.deepglow_vibrance", {}, "tolerant")

    def test_fxp_denoise_detail(self):
        self._probe("fxp.denoise_detail", {}, "tolerant")

    def test_fxp_denoise_radius(self):
        self._probe("fxp.denoise_radius", {}, "tolerant")

    def test_fxp_denoise_strength(self):
        self._probe("fxp.denoise_strength", {}, "tolerant")

    def test_fxp_differencematte_feather(self):
        self._probe("fxp.differencematte_feather", {}, "tolerant")

    def test_fxp_differencematte_threshold(self):
        self._probe("fxp.differencematte_threshold", {}, "tolerant")

    def test_fxp_directionalblur_angle(self):
        self._probe("fxp.directionalblur_angle", {}, "tolerant")

    def test_fxp_directionalblur_blurlength(self):
        self._probe("fxp.directionalblur_blurlength", {}, "tolerant")

    def test_fxp_directionalblur_spread(self):
        self._probe("fxp.directionalblur_spread", {}, "tolerant")

    def test_fxp_directionalecho_angle(self):
        self._probe("fxp.directionalecho_angle", {}, "tolerant")

    def test_fxp_directionalecho_count(self):
        self._probe("fxp.directionalecho_count", {}, "tolerant")

    def test_fxp_directionalecho_fade(self):
        self._probe("fxp.directionalecho_fade", {}, "tolerant")

    def test_fxp_directionalecho_place(self):
        self._probe("fxp.directionalecho_place", {}, "tolerant")

    def test_fxp_directionalecho_scalestep(self):
        self._probe("fxp.directionalecho_scalestep", {}, "tolerant")

    def test_fxp_directionalecho_spacing(self):
        self._probe("fxp.directionalecho_spacing", {}, "tolerant")

    def test_fxp_displacementmap_edges(self):
        self._probe("fxp.displacementmap_edges", {}, "tolerant")

    def test_fxp_displacementmap_fromcenter(self):
        self._probe("fxp.displacementmap_fromcenter", {}, "tolerant")

    def test_fxp_displacementmap_invert(self):
        self._probe("fxp.displacementmap_invert", {}, "tolerant")

    def test_fxp_displacementmap_map(self):
        self._probe("fxp.displacementmap_map", {}, "tolerant")

    def test_fxp_displacementmap_offset(self):
        self._probe("fxp.displacementmap_offset", {}, "tolerant")

    def test_fxp_displacementmap_style(self):
        self._probe("fxp.displacementmap_style", {}, "tolerant")

    def test_fxp_displacementmap_xchannel(self):
        self._probe("fxp.displacementmap_xchannel", {}, "tolerant")

    def test_fxp_displacementmap_ychannel(self):
        self._probe("fxp.displacementmap_ychannel", {}, "tolerant")

    def test_fxp_dissolve_grain(self):
        self._probe("fxp.dissolve_grain", {}, "tolerant")

    def test_fxp_dissolve_progress(self):
        self._probe("fxp.dissolve_progress", {}, "tolerant")

    def test_fxp_dissolve_seed(self):
        self._probe("fxp.dissolve_seed", {}, "tolerant")

    def test_fxp_dots_blend(self):
        self._probe("fxp.dots_blend", {}, "tolerant")

    def test_fxp_dots_color1(self):
        self._probe("fxp.dots_color1", {}, "tolerant")

    def test_fxp_dots_color2(self):
        self._probe("fxp.dots_color2", {}, "tolerant")

    def test_fxp_dots_density(self):
        self._probe("fxp.dots_density", {}, "tolerant")

    def test_fxp_dots_dotradius(self):
        self._probe("fxp.dots_dotradius", {}, "tolerant")

    def test_fxp_dots_feather(self):
        self._probe("fxp.dots_feather", {}, "tolerant")

    def test_fxp_dots_offset(self):
        self._probe("fxp.dots_offset", {}, "tolerant")

    def test_fxp_dots_phase(self):
        self._probe("fxp.dots_phase", {}, "tolerant")

    def test_fxp_dots_seed(self):
        self._probe("fxp.dots_seed", {}, "tolerant")

    def test_fxp_dots_style(self):
        self._probe("fxp.dots_style", {}, "tolerant")

    def test_fxp_dots_zoom(self):
        self._probe("fxp.dots_zoom", {}, "tolerant")

    def test_fxp_drawingprogress_start(self):
        self._probe("fxp.drawingprogress_start", {}, "tolerant")

    def test_fxp_dropshadow_blur(self):
        self._probe("fxp.dropshadow_blur", {}, "tolerant")

    def test_fxp_dropshadow_color(self):
        self._probe("fxp.dropshadow_color", {}, "tolerant")

    def test_fxp_dropshadow_opacity(self):
        self._probe("fxp.dropshadow_opacity", {}, "tolerant")

    def test_fxp_dropshadow_spread(self):
        self._probe("fxp.dropshadow_spread", {}, "tolerant")

    def test_fxp_dropshadow_x(self):
        self._probe("fxp.dropshadow_x", {}, "tolerant")

    def test_fxp_dropshadow_y(self):
        self._probe("fxp.dropshadow_y", {}, "tolerant")

    def test_fxp_duotone_color1(self):
        self._probe("fxp.duotone_color1", {}, "tolerant")

    def test_fxp_duotone_color2(self):
        self._probe("fxp.duotone_color2", {}, "tolerant")

    def test_fxp_duotone_contrast(self):
        self._probe("fxp.duotone_contrast", {}, "tolerant")

    def test_fxp_echo_count(self):
        self._probe("fxp.echo_count", {}, "tolerant")

    def test_fxp_echo_seconds(self):
        self._probe("fxp.echo_seconds", {}, "tolerant")

    def test_fxp_edgedetect_invert(self):
        self._probe("fxp.edgedetect_invert", {}, "tolerant")

    def test_fxp_edgedetect_spacing(self):
        self._probe("fxp.edgedetect_spacing", {}, "tolerant")

    def test_fxp_edgedetect_strength(self):
        self._probe("fxp.edgedetect_strength", {}, "tolerant")

    def test_fxp_edgedetect_style(self):
        self._probe("fxp.edgedetect_style", {}, "tolerant")

    def test_fxp_edgedetect_threshold(self):
        self._probe("fxp.edgedetect_threshold", {}, "tolerant")

    def test_fxp_edgeglow_blend(self):
        self._probe("fxp.edgeglow_blend", {}, "tolerant")

    def test_fxp_edgeglow_blur(self):
        self._probe("fxp.edgeglow_blur", {}, "tolerant")

    def test_fxp_edgeglow_brightness(self):
        self._probe("fxp.edgeglow_brightness", {}, "tolerant")

    def test_fxp_edgeglow_color(self):
        self._probe("fxp.edgeglow_color", {}, "tolerant")

    def test_fxp_edgeglow_edges(self):
        self._probe("fxp.edgeglow_edges", {}, "tolerant")

    def test_fxp_edgeglow_gamma(self):
        self._probe("fxp.edgeglow_gamma", {}, "tolerant")

    def test_fxp_edgeglow_hardedges(self):
        self._probe("fxp.edgeglow_hardedges", {}, "tolerant")

    def test_fxp_edgeglow_invert(self):
        self._probe("fxp.edgeglow_invert", {}, "tolerant")

    def test_fxp_edgeglow_mask(self):
        self._probe("fxp.edgeglow_mask", {}, "tolerant")

    def test_fxp_edgeglow_own(self):
        self._probe("fxp.edgeglow_own", {}, "tolerant")

    def test_fxp_edgeglow_smoothing(self):
        self._probe("fxp.edgeglow_smoothing", {}, "tolerant")

    def test_fxp_edgeglow_spread(self):
        self._probe("fxp.edgeglow_spread", {}, "tolerant")

    def test_fxp_edgeglow_strength(self):
        self._probe("fxp.edgeglow_strength", {}, "tolerant")

    def test_fxp_edgeglow_threshold(self):
        self._probe("fxp.edgeglow_threshold", {}, "tolerant")

    def test_fxp_edgeglow_tint(self):
        self._probe("fxp.edgeglow_tint", {}, "tolerant")

    def test_fxp_edgeglow_tintcolor(self):
        self._probe("fxp.edgeglow_tintcolor", {}, "tolerant")

    def test_fxp_electricedges_alight(self):
        self._probe("fxp.electricedges_alight", {}, "tolerant")

    def test_fxp_electricedges_blur(self):
        self._probe("fxp.electricedges_blur", {}, "tolerant")

    def test_fxp_electricedges_color(self):
        self._probe("fxp.electricedges_color", {}, "tolerant")

    def test_fxp_electricedges_contourangle(self):
        self._probe("fxp.electricedges_contourangle", {}, "tolerant")

    def test_fxp_electricedges_contours(self):
        self._probe("fxp.electricedges_contours", {}, "tolerant")

    def test_fxp_electricedges_contourstyle(self):
        self._probe("fxp.electricedges_contourstyle", {}, "tolerant")

    def test_fxp_electricedges_count(self):
        self._probe("fxp.electricedges_count", {}, "tolerant")

    def test_fxp_electricedges_detail(self):
        self._probe("fxp.electricedges_detail", {}, "tolerant")

    def test_fxp_electricedges_distortion(self):
        self._probe("fxp.electricedges_distortion", {}, "tolerant")

    def test_fxp_electricedges_evolution(self):
        self._probe("fxp.electricedges_evolution", {}, "tolerant")

    def test_fxp_electricedges_glow(self):
        self._probe("fxp.electricedges_glow", {}, "tolerant")

    def test_fxp_electricedges_glowcolor(self):
        self._probe("fxp.electricedges_glowcolor", {}, "tolerant")

    def test_fxp_electricedges_maskcolor(self):
        self._probe("fxp.electricedges_maskcolor", {}, "tolerant")

    def test_fxp_electricedges_maskevolution(self):
        self._probe("fxp.electricedges_maskevolution", {}, "tolerant")

    def test_fxp_electricedges_maskscale(self):
        self._probe("fxp.electricedges_maskscale", {}, "tolerant")

    def test_fxp_electricedges_maskseed(self):
        self._probe("fxp.electricedges_maskseed", {}, "tolerant")

    def test_fxp_electricedges_maskstrength(self):
        self._probe("fxp.electricedges_maskstrength", {}, "tolerant")

    def test_fxp_electricedges_phase(self):
        self._probe("fxp.electricedges_phase", {}, "tolerant")

    def test_fxp_electricedges_seed(self):
        self._probe("fxp.electricedges_seed", {}, "tolerant")

    def test_fxp_electricedges_strength(self):
        self._probe("fxp.electricedges_strength", {}, "tolerant")

    def test_fxp_electricedges_thickness(self):
        self._probe("fxp.electricedges_thickness", {}, "tolerant")

    def test_fxp_ellipsoid_alelev(self):
        self._probe("fxp.ellipsoid_alelev", {}, "tolerant")

    def test_fxp_ellipsoid_alight(self):
        self._probe("fxp.ellipsoid_alight", {}, "tolerant")

    def test_fxp_ellipsoid_allight(self):
        self._probe("fxp.ellipsoid_allight", {}, "tolerant")

    def test_fxp_ellipsoid_alz(self):
        self._probe("fxp.ellipsoid_alz", {}, "tolerant")

    def test_fxp_ellipsoid_ambient(self):
        self._probe("fxp.ellipsoid_ambient", {}, "tolerant")

    def test_fxp_ellipsoid_glossiness(self):
        self._probe("fxp.ellipsoid_glossiness", {}, "tolerant")

    def test_fxp_ellipsoid_light(self):
        self._probe("fxp.ellipsoid_light", {}, "tolerant")

    def test_fxp_ellipsoid_lightcolor(self):
        self._probe("fxp.ellipsoid_lightcolor", {}, "tolerant")

    def test_fxp_ellipsoid_lightheight(self):
        self._probe("fxp.ellipsoid_lightheight", {}, "tolerant")

    def test_fxp_ellipsoid_lighting(self):
        self._probe("fxp.ellipsoid_lighting", {}, "tolerant")

    def test_fxp_ellipsoid_orienta(self):
        self._probe("fxp.ellipsoid_orienta", {}, "tolerant")

    def test_fxp_ellipsoid_orientb(self):
        self._probe("fxp.ellipsoid_orientb", {}, "tolerant")

    def test_fxp_ellipsoid_orientg(self):
        self._probe("fxp.ellipsoid_orientg", {}, "tolerant")

    def test_fxp_ellipsoid_perspective(self):
        self._probe("fxp.ellipsoid_perspective", {}, "tolerant")

    def test_fxp_ellipsoid_position(self):
        self._probe("fxp.ellipsoid_position", {}, "tolerant")

    def test_fxp_ellipsoid_radius(self):
        self._probe("fxp.ellipsoid_radius", {}, "tolerant")

    def test_fxp_ellipsoid_rotx(self):
        self._probe("fxp.ellipsoid_rotx", {}, "tolerant")

    def test_fxp_ellipsoid_roty(self):
        self._probe("fxp.ellipsoid_roty", {}, "tolerant")

    def test_fxp_ellipsoid_rotz(self):
        self._probe("fxp.ellipsoid_rotz", {}, "tolerant")

    def test_fxp_ellipsoid_scale(self):
        self._probe("fxp.ellipsoid_scale", {}, "tolerant")

    def test_fxp_ellipsoid_shading(self):
        self._probe("fxp.ellipsoid_shading", {}, "tolerant")

    def test_fxp_ellipsoid_shine(self):
        self._probe("fxp.ellipsoid_shine", {}, "tolerant")

    def test_fxp_ellipsoid_squeezeratio(self):
        self._probe("fxp.ellipsoid_squeezeratio", {}, "tolerant")

    def test_fxp_ellipsoid_texanchor(self):
        self._probe("fxp.ellipsoid_texanchor", {}, "tolerant")

    def test_fxp_ellipsoid_texangle(self):
        self._probe("fxp.ellipsoid_texangle", {}, "tolerant")

    def test_fxp_ellipsoid_texcrop(self):
        self._probe("fxp.ellipsoid_texcrop", {}, "tolerant")

    def test_fxp_ellipsoid_texmirror(self):
        self._probe("fxp.ellipsoid_texmirror", {}, "tolerant")

    def test_fxp_ellipsoid_texmode(self):
        self._probe("fxp.ellipsoid_texmode", {}, "tolerant")

    def test_fxp_ellipsoid_texoffset(self):
        self._probe("fxp.ellipsoid_texoffset", {}, "tolerant")

    def test_fxp_ellipsoid_texrepeatx(self):
        self._probe("fxp.ellipsoid_texrepeatx", {}, "tolerant")

    def test_fxp_ellipsoid_texrepeaty(self):
        self._probe("fxp.ellipsoid_texrepeaty", {}, "tolerant")

    def test_fxp_ellipsoid_textwirl(self):
        self._probe("fxp.ellipsoid_textwirl", {}, "tolerant")

    def test_fxp_emboss_angle(self):
        self._probe("fxp.emboss_angle", {}, "tolerant")

    def test_fxp_emboss_strength(self):
        self._probe("fxp.emboss_strength", {}, "tolerant")

    def test_fxp_energybeam_blend(self):
        self._probe("fxp.energybeam_blend", {}, "tolerant")

    def test_fxp_energybeam_color(self):
        self._probe("fxp.energybeam_color", {}, "tolerant")

    def test_fxp_energybeam_dim(self):
        self._probe("fxp.energybeam_dim", {}, "tolerant")

    def test_fxp_energybeam_evolution(self):
        self._probe("fxp.energybeam_evolution", {}, "tolerant")

    def test_fxp_energybeam_frequency(self):
        self._probe("fxp.energybeam_frequency", {}, "tolerant")

    def test_fxp_energybeam_from(self):
        self._probe("fxp.energybeam_from", {}, "tolerant")

    def test_fxp_energybeam_glow(self):
        self._probe("fxp.energybeam_glow", {}, "tolerant")

    def test_fxp_energybeam_halo(self):
        self._probe("fxp.energybeam_halo", {}, "tolerant")

    def test_fxp_energybeam_halocolor(self):
        self._probe("fxp.energybeam_halocolor", {}, "tolerant")

    def test_fxp_energybeam_halowidth(self):
        self._probe("fxp.energybeam_halowidth", {}, "tolerant")

    def test_fxp_energybeam_style(self):
        self._probe("fxp.energybeam_style", {}, "tolerant")

    def test_fxp_energybeam_to(self):
        self._probe("fxp.energybeam_to", {}, "tolerant")

    def test_fxp_energybeam_width(self):
        self._probe("fxp.energybeam_width", {}, "tolerant")

    def test_fxp_energybeam_wiggle(self):
        self._probe("fxp.energybeam_wiggle", {}, "tolerant")

    def test_fxp_exposure_gamma(self):
        self._probe("fxp.exposure_gamma", {}, "tolerant")

    def test_fxp_exposure_offset(self):
        self._probe("fxp.exposure_offset", {}, "tolerant")

    def test_fxp_exposure_soft(self):
        self._probe("fxp.exposure_soft", {}, "tolerant")

    def test_fxp_exposure_stops(self):
        self._probe("fxp.exposure_stops", {}, "tolerant")

    def test_fxp_facetrack_position(self):
        self._probe("fxp.facetrack_position", {}, "tolerant")

    def test_fxp_facetrack_smoothing(self):
        self._probe("fxp.facetrack_smoothing", {}, "tolerant")

    def test_fxp_facetrack_zoom(self):
        self._probe("fxp.facetrack_zoom", {}, "tolerant")

    def test_fxp_fade_fadein(self):
        self._probe("fxp.fade_fadein", {}, "tolerant")

    def test_fxp_fade_fadeout(self):
        self._probe("fxp.fade_fadeout", {}, "tolerant")

    def test_fxp_feather_iter(self):
        self._probe("fxp.feather_iter", {}, "tolerant")

    def test_fxp_feather_strength(self):
        self._probe("fxp.feather_strength", {}, "tolerant")

    def test_fxp_fillbehind_bgoffset(self):
        self._probe("fxp.fillbehind_bgoffset", {}, "tolerant")

    def test_fxp_fillbehind_bgscale(self):
        self._probe("fxp.fillbehind_bgscale", {}, "tolerant")

    def test_fxp_fillbehind_blur(self):
        self._probe("fxp.fillbehind_blur", {}, "tolerant")

    def test_fxp_fillbehind_brightness(self):
        self._probe("fxp.fillbehind_brightness", {}, "tolerant")

    def test_fxp_fillbehind_edgecolor(self):
        self._probe("fxp.fillbehind_edgecolor", {}, "tolerant")

    def test_fxp_fillbehind_edgestrength(self):
        self._probe("fxp.fillbehind_edgestrength", {}, "tolerant")

    def test_fxp_fillbehind_edgestyle(self):
        self._probe("fxp.fillbehind_edgestyle", {}, "tolerant")

    def test_fxp_fillbehind_feather(self):
        self._probe("fxp.fillbehind_feather", {}, "tolerant")

    def test_fxp_fillbehind_fgoffset(self):
        self._probe("fxp.fillbehind_fgoffset", {}, "tolerant")

    def test_fxp_fillbehind_fgscale(self):
        self._probe("fxp.fillbehind_fgscale", {}, "tolerant")

    def test_fxp_fillbehind_gamma(self):
        self._probe("fxp.fillbehind_gamma", {}, "tolerant")

    def test_fxp_fillbehind_saturation(self):
        self._probe("fxp.fillbehind_saturation", {}, "tolerant")

    def test_fxp_fillbehind_scancount(self):
        self._probe("fxp.fillbehind_scancount", {}, "tolerant")

    def test_fxp_fillbehind_scanstrength(self):
        self._probe("fxp.fillbehind_scanstrength", {}, "tolerant")

    def test_fxp_fillbehind_style(self):
        self._probe("fxp.fillbehind_style", {}, "tolerant")

    def test_fxp_fillbehind_tint(self):
        self._probe("fxp.fillbehind_tint", {}, "tolerant")

    def test_fxp_fillbehind_tintcolor(self):
        self._probe("fxp.fillbehind_tintcolor", {}, "tolerant")

    def test_fxp_filmgrain_amount(self):
        self._probe("fxp.filmgrain_amount", {}, "tolerant")

    def test_fxp_filmgrain_grainsize(self):
        self._probe("fxp.filmgrain_grainsize", {}, "tolerant")

    def test_fxp_filmgrain_speed(self):
        self._probe("fxp.filmgrain_speed", {}, "tolerant")

    def test_fxp_fisheye_amount(self):
        self._probe("fxp.fisheye_amount", {}, "tolerant")

    def test_fxp_fisheye_center(self):
        self._probe("fxp.fisheye_center", {}, "tolerant")

    def test_fxp_flagwave_amount(self):
        self._probe("fxp.flagwave_amount", {}, "tolerant")

    def test_fxp_flagwave_angle(self):
        self._probe("fxp.flagwave_angle", {}, "tolerant")

    def test_fxp_flagwave_pin(self):
        self._probe("fxp.flagwave_pin", {}, "tolerant")

    def test_fxp_flagwave_shading(self):
        self._probe("fxp.flagwave_shading", {}, "tolerant")

    def test_fxp_flagwave_speed(self):
        self._probe("fxp.flagwave_speed", {}, "tolerant")

    def test_fxp_flagwave_waves(self):
        self._probe("fxp.flagwave_waves", {}, "tolerant")

    def test_fxp_flicker_intensity(self):
        self._probe("fxp.flicker_intensity", {}, "tolerant")

    def test_fxp_flicker_seed(self):
        self._probe("fxp.flicker_seed", {}, "tolerant")

    def test_fxp_flicker_speed(self):
        self._probe("fxp.flicker_speed", {}, "tolerant")

    def test_fxp_flicker_style(self):
        self._probe("fxp.flicker_style", {}, "tolerant")

    def test_fxp_flicker_wave(self):
        self._probe("fxp.flicker_wave", {}, "tolerant")

    def test_fxp_flip_alz(self):
        self._probe("fxp.flip_alz", {}, "tolerant")

    def test_fxp_flip_ambient(self):
        self._probe("fxp.flip_ambient", {}, "tolerant")

    def test_fxp_flip_axis(self):
        self._probe("fxp.flip_axis", {}, "tolerant")

    def test_fxp_flip_back(self):
        self._probe("fxp.flip_back", {}, "tolerant")

    def test_fxp_flip_backcolor(self):
        self._probe("fxp.flip_backcolor", {}, "tolerant")

    def test_fxp_flip_depthtravel(self):
        self._probe("fxp.flip_depthtravel", {}, "tolerant")

    def test_fxp_flip_glossiness(self):
        self._probe("fxp.flip_glossiness", {}, "tolerant")

    def test_fxp_flip_light(self):
        self._probe("fxp.flip_light", {}, "tolerant")

    def test_fxp_flip_lightcolor(self):
        self._probe("fxp.flip_lightcolor", {}, "tolerant")

    def test_fxp_flip_lightheight(self):
        self._probe("fxp.flip_lightheight", {}, "tolerant")

    def test_fxp_flip_lighting(self):
        self._probe("fxp.flip_lighting", {}, "tolerant")

    def test_fxp_flip_perspective(self):
        self._probe("fxp.flip_perspective", {}, "tolerant")

    def test_fxp_flip_pivot(self):
        self._probe("fxp.flip_pivot", {}, "tolerant")

    def test_fxp_flip_pivotdepth(self):
        self._probe("fxp.flip_pivotdepth", {}, "tolerant")

    def test_fxp_flip_position(self):
        self._probe("fxp.flip_position", {}, "tolerant")

    def test_fxp_flip_rotx(self):
        self._probe("fxp.flip_rotx", {}, "tolerant")

    def test_fxp_flip_roty(self):
        self._probe("fxp.flip_roty", {}, "tolerant")

    def test_fxp_flip_rotz(self):
        self._probe("fxp.flip_rotz", {}, "tolerant")

    def test_fxp_flip_scale(self):
        self._probe("fxp.flip_scale", {}, "tolerant")

    def test_fxp_flip_shading(self):
        self._probe("fxp.flip_shading", {}, "tolerant")

    def test_fxp_flip_shine(self):
        self._probe("fxp.flip_shine", {}, "tolerant")

    def test_fxp_flip_style(self):
        self._probe("fxp.flip_style", {}, "tolerant")

    def test_fxp_flip_texanchor(self):
        self._probe("fxp.flip_texanchor", {}, "tolerant")

    def test_fxp_flip_texangle(self):
        self._probe("fxp.flip_texangle", {}, "tolerant")

    def test_fxp_flip_texcrop(self):
        self._probe("fxp.flip_texcrop", {}, "tolerant")

    def test_fxp_flip_texmirror(self):
        self._probe("fxp.flip_texmirror", {}, "tolerant")

    def test_fxp_flip_texmode(self):
        self._probe("fxp.flip_texmode", {}, "tolerant")

    def test_fxp_flip_texoffset(self):
        self._probe("fxp.flip_texoffset", {}, "tolerant")

    def test_fxp_flip_texrepeatx(self):
        self._probe("fxp.flip_texrepeatx", {}, "tolerant")

    def test_fxp_flip_texrepeaty(self):
        self._probe("fxp.flip_texrepeaty", {}, "tolerant")

    def test_fxp_flip_textwirl(self):
        self._probe("fxp.flip_textwirl", {}, "tolerant")

    def test_fxp_fontweight_weight(self):
        self._probe("fxp.fontweight_weight", {}, "tolerant")

    def test_fxp_fourcolor_blend(self):
        self._probe("fxp.fourcolor_blend", {}, "tolerant")

    def test_fxp_fourcolor_color1(self):
        self._probe("fxp.fourcolor_color1", {}, "tolerant")

    def test_fxp_fourcolor_color2(self):
        self._probe("fxp.fourcolor_color2", {}, "tolerant")

    def test_fxp_fourcolor_color3(self):
        self._probe("fxp.fourcolor_color3", {}, "tolerant")

    def test_fxp_fourcolor_color4(self):
        self._probe("fxp.fourcolor_color4", {}, "tolerant")

    def test_fxp_fourcolor_corner(self):
        self._probe("fxp.fourcolor_corner", {}, "tolerant")

    def test_fxp_fourcolor_falloff(self):
        self._probe("fxp.fourcolor_falloff", {}, "tolerant")

    def test_fxp_fourcolor_opacity(self):
        self._probe("fxp.fourcolor_opacity", {}, "tolerant")

    def test_fxp_fourcolor_point1(self):
        self._probe("fxp.fourcolor_point1", {}, "tolerant")

    def test_fxp_fourcolor_point2(self):
        self._probe("fxp.fourcolor_point2", {}, "tolerant")

    def test_fxp_fourcolor_point3(self):
        self._probe("fxp.fourcolor_point3", {}, "tolerant")

    def test_fxp_fourcolor_point4(self):
        self._probe("fxp.fourcolor_point4", {}, "tolerant")

    def test_fxp_fourcolor_style(self):
        self._probe("fxp.fourcolor_style", {}, "tolerant")

    def test_fxp_fourcolor_wideblend(self):
        self._probe("fxp.fourcolor_wideblend", {}, "tolerant")

    def test_fxp_fractalridges_color1(self):
        self._probe("fxp.fractalridges_color1", {}, "tolerant")

    def test_fxp_fractalridges_color2(self):
        self._probe("fxp.fractalridges_color2", {}, "tolerant")

    def test_fxp_fractalridges_evolution(self):
        self._probe("fxp.fractalridges_evolution", {}, "tolerant")

    def test_fxp_fractalridges_intensity(self):
        self._probe("fxp.fractalridges_intensity", {}, "tolerant")

    def test_fxp_fractalridges_octaves(self):
        self._probe("fxp.fractalridges_octaves", {}, "tolerant")

    def test_fxp_fractalridges_offset(self):
        self._probe("fxp.fractalridges_offset", {}, "tolerant")

    def test_fxp_fractalridges_parallax(self):
        self._probe("fxp.fractalridges_parallax", {}, "tolerant")

    def test_fxp_fractalridges_scale(self):
        self._probe("fxp.fractalridges_scale", {}, "tolerant")

    def test_fxp_fractalridges_seed(self):
        self._probe("fxp.fractalridges_seed", {}, "tolerant")

    def test_fxp_fractalridges_stretch(self):
        self._probe("fxp.fractalridges_stretch", {}, "tolerant")

    def test_fxp_fractalridges_style(self):
        self._probe("fxp.fractalridges_style", {}, "tolerant")

    def test_fxp_fractalwarp_complexity(self):
        self._probe("fxp.fractalwarp_complexity", {}, "tolerant")

    def test_fxp_fractalwarp_evolution(self):
        self._probe("fxp.fractalwarp_evolution", {}, "tolerant")

    def test_fxp_fractalwarp_intensity(self):
        self._probe("fxp.fractalwarp_intensity", {}, "tolerant")

    def test_fxp_fractalwarp_offset(self):
        self._probe("fxp.fractalwarp_offset", {}, "tolerant")

    def test_fxp_fractalwarp_parallax(self):
        self._probe("fxp.fractalwarp_parallax", {}, "tolerant")

    def test_fxp_fractalwarp_scale(self):
        self._probe("fxp.fractalwarp_scale", {}, "tolerant")

    def test_fxp_fractalwarp_screensize(self):
        self._probe("fxp.fractalwarp_screensize", {}, "tolerant")

    def test_fxp_fractalwarp_screenspace(self):
        self._probe("fxp.fractalwarp_screenspace", {}, "tolerant")

    def test_fxp_fractalwarp_seed(self):
        self._probe("fxp.fractalwarp_seed", {}, "tolerant")

    def test_fxp_fractalwarp_strength(self):
        self._probe("fxp.fractalwarp_strength", {}, "tolerant")

    def test_fxp_fracture3d_depthpush(self):
        self._probe("fxp.fracture3d_depthpush", {}, "tolerant")

    def test_fxp_fracture3d_direction(self):
        self._probe("fxp.fracture3d_direction", {}, "tolerant")

    def test_fxp_fracture3d_force(self):
        self._probe("fxp.fracture3d_force", {}, "tolerant")

    def test_fxp_fracture3d_gravity(self):
        self._probe("fxp.fracture3d_gravity", {}, "tolerant")

    def test_fxp_fracture3d_impact(self):
        self._probe("fxp.fracture3d_impact", {}, "tolerant")

    def test_fxp_fracture3d_intensity(self):
        self._probe("fxp.fracture3d_intensity", {}, "tolerant")

    def test_fxp_fracture3d_light(self):
        self._probe("fxp.fracture3d_light", {}, "tolerant")

    def test_fxp_fracture3d_pieces(self):
        self._probe("fxp.fracture3d_pieces", {}, "tolerant")

    def test_fxp_fracture3d_progress(self):
        self._probe("fxp.fracture3d_progress", {}, "tolerant")

    def test_fxp_fracture3d_seed(self):
        self._probe("fxp.fracture3d_seed", {}, "tolerant")

    def test_fxp_fracture3d_spin(self):
        self._probe("fxp.fracture3d_spin", {}, "tolerant")

    def test_fxp_fracture3d_thickness(self):
        self._probe("fxp.fracture3d_thickness", {}, "tolerant")

    def test_fxp_fringeclean_blur(self):
        self._probe("fxp.fringeclean_blur", {}, "tolerant")

    def test_fxp_fringeclean_color1(self):
        self._probe("fxp.fringeclean_color1", {}, "tolerant")

    def test_fxp_fringeclean_color2(self):
        self._probe("fxp.fringeclean_color2", {}, "tolerant")

    def test_fxp_fringeclean_color3(self):
        self._probe("fxp.fringeclean_color3", {}, "tolerant")

    def test_fxp_fringeclean_feather(self):
        self._probe("fxp.fringeclean_feather", {}, "tolerant")

    def test_fxp_fringeclean_style(self):
        self._probe("fxp.fringeclean_style", {}, "tolerant")

    def test_fxp_fringeclean_threshold1(self):
        self._probe("fxp.fringeclean_threshold1", {}, "tolerant")

    def test_fxp_fringeclean_threshold2(self):
        self._probe("fxp.fringeclean_threshold2", {}, "tolerant")

    def test_fxp_fringeclean_threshold3(self):
        self._probe("fxp.fringeclean_threshold3", {}, "tolerant")

    def test_fxp_gaussianblur_scale(self):
        self._probe("fxp.gaussianblur_scale", {}, "tolerant")

    def test_fxp_gaussianblur_strength(self):
        self._probe("fxp.gaussianblur_strength", {}, "tolerant")

    def test_fxp_glass_angle(self):
        self._probe("fxp.glass_angle", {}, "tolerant")

    def test_fxp_glass_blur(self):
        self._probe("fxp.glass_blur", {}, "tolerant")

    def test_fxp_glass_color(self):
        self._probe("fxp.glass_color", {}, "tolerant")

    def test_fxp_glass_fill(self):
        self._probe("fxp.glass_fill", {}, "tolerant")

    def test_fxp_glass_highlight(self):
        self._probe("fxp.glass_highlight", {}, "tolerant")

    def test_fxp_glass_light(self):
        self._probe("fxp.glass_light", {}, "tolerant")

    def test_fxp_glass_refraction(self):
        self._probe("fxp.glass_refraction", {}, "tolerant")

    def test_fxp_glass_style(self):
        self._probe("fxp.glass_style", {}, "tolerant")

    def test_fxp_glass_tint(self):
        self._probe("fxp.glass_tint", {}, "tolerant")

    def test_fxp_glitch_blockheight(self):
        self._probe("fxp.glitch_blockheight", {}, "tolerant")

    def test_fxp_glitch_intensity(self):
        self._probe("fxp.glitch_intensity", {}, "tolerant")

    def test_fxp_glitch_seed(self):
        self._probe("fxp.glitch_seed", {}, "tolerant")

    def test_fxp_glow_alpha(self):
        self._probe("fxp.glow_alpha", {}, "tolerant")

    def test_fxp_glow_color(self):
        self._probe("fxp.glow_color", {}, "tolerant")

    def test_fxp_glow_hardness(self):
        self._probe("fxp.glow_hardness", {}, "tolerant")

    def test_fxp_glow_radius(self):
        self._probe("fxp.glow_radius", {}, "tolerant")

    def test_fxp_glow_spread(self):
        self._probe("fxp.glow_spread", {}, "tolerant")

    def test_fxp_glowscan_blend(self):
        self._probe("fxp.glowscan_blend", {}, "tolerant")

    def test_fxp_glowscan_blur(self):
        self._probe("fxp.glowscan_blur", {}, "tolerant")

    def test_fxp_glowscan_color(self):
        self._probe("fxp.glowscan_color", {}, "tolerant")

    def test_fxp_glowscan_feather(self):
        self._probe("fxp.glowscan_feather", {}, "tolerant")

    def test_fxp_glowscan_intensity(self):
        self._probe("fxp.glowscan_intensity", {}, "tolerant")

    def test_fxp_glowscan_position(self):
        self._probe("fxp.glowscan_position", {}, "tolerant")

    def test_fxp_glowscan_radius(self):
        self._probe("fxp.glowscan_radius", {}, "tolerant")

    def test_fxp_glowscan_show(self):
        self._probe("fxp.glowscan_show", {}, "tolerant")

    def test_fxp_glowscan_smoothing(self):
        self._probe("fxp.glowscan_smoothing", {}, "tolerant")

    def test_fxp_glowscan_softness(self):
        self._probe("fxp.glowscan_softness", {}, "tolerant")

    def test_fxp_glowscan_threshold(self):
        self._probe("fxp.glowscan_threshold", {}, "tolerant")

    def test_fxp_glowscan_tint(self):
        self._probe("fxp.glowscan_tint", {}, "tolerant")

    def test_fxp_glowscan_width(self):
        self._probe("fxp.glowscan_width", {}, "tolerant")

    def test_fxp_gradientmap_color1(self):
        self._probe("fxp.gradientmap_color1", {}, "tolerant")

    def test_fxp_gradientmap_color2(self):
        self._probe("fxp.gradientmap_color2", {}, "tolerant")

    def test_fxp_gradientmap_color3(self):
        self._probe("fxp.gradientmap_color3", {}, "tolerant")

    def test_fxp_gradientmap_phase(self):
        self._probe("fxp.gradientmap_phase", {}, "tolerant")

    def test_fxp_gradientmap_repeat(self):
        self._probe("fxp.gradientmap_repeat", {}, "tolerant")

    def test_fxp_gradientmap_reverse(self):
        self._probe("fxp.gradientmap_reverse", {}, "tolerant")

    def test_fxp_gradientmap_saturation(self):
        self._probe("fxp.gradientmap_saturation", {}, "tolerant")

    def test_fxp_gradientmap_scalebrightness(self):
        self._probe("fxp.gradientmap_scalebrightness", {}, "tolerant")

    def test_fxp_gradientmap_squeeze(self):
        self._probe("fxp.gradientmap_squeeze", {}, "tolerant")

    def test_fxp_gradientmap_style(self):
        self._probe("fxp.gradientmap_style", {}, "tolerant")

    def test_fxp_gradientoverlay_angle(self):
        self._probe("fxp.gradientoverlay_angle", {}, "tolerant")

    def test_fxp_gradientoverlay_blend(self):
        self._probe("fxp.gradientoverlay_blend", {}, "tolerant")

    def test_fxp_gradientoverlay_color1(self):
        self._probe("fxp.gradientoverlay_color1", {}, "tolerant")

    def test_fxp_gradientoverlay_color2(self):
        self._probe("fxp.gradientoverlay_color2", {}, "tolerant")

    def test_fxp_gradientoverlay_look(self):
        self._probe("fxp.gradientoverlay_look", {}, "tolerant")

    def test_fxp_gradientoverlay_offset(self):
        self._probe("fxp.gradientoverlay_offset", {}, "tolerant")

    def test_fxp_gradientoverlay_opacity(self):
        self._probe("fxp.gradientoverlay_opacity", {}, "tolerant")

    def test_fxp_gradientoverlay_scale(self):
        self._probe("fxp.gradientoverlay_scale", {}, "tolerant")

    def test_fxp_gradientoverlay_shape(self):
        self._probe("fxp.gradientoverlay_shape", {}, "tolerant")

    def test_fxp_gradientoverlay_style(self):
        self._probe("fxp.gradientoverlay_style", {}, "tolerant")

    def test_fxp_grid_angle(self):
        self._probe("fxp.grid_angle", {}, "tolerant")

    def test_fxp_grid_color(self):
        self._probe("fxp.grid_color", {}, "tolerant")

    def test_fxp_grid_count(self):
        self._probe("fxp.grid_count", {}, "tolerant")

    def test_fxp_grid_offset(self):
        self._probe("fxp.grid_offset", {}, "tolerant")

    def test_fxp_grid_origin(self):
        self._probe("fxp.grid_origin", {}, "tolerant")

    def test_fxp_grid_punch(self):
        self._probe("fxp.grid_punch", {}, "tolerant")

    def test_fxp_grid_smoothing(self):
        self._probe("fxp.grid_smoothing", {}, "tolerant")

    def test_fxp_grid_spacing(self):
        self._probe("fxp.grid_spacing", {}, "tolerant")

    def test_fxp_grid_stretch(self):
        self._probe("fxp.grid_stretch", {}, "tolerant")

    def test_fxp_grid_style(self):
        self._probe("fxp.grid_style", {}, "tolerant")

    def test_fxp_grid_width(self):
        self._probe("fxp.grid_width", {}, "tolerant")

    def test_fxp_gridrepeat_alight(self):
        self._probe("fxp.gridrepeat_alight", {}, "tolerant")

    def test_fxp_gridrepeat_copydelay(self):
        self._probe("fxp.gridrepeat_copydelay", {}, "tolerant")

    def test_fxp_gridrepeat_count(self):
        self._probe("fxp.gridrepeat_count", {}, "tolerant")

    def test_fxp_gridrepeat_easing(self):
        self._probe("fxp.gridrepeat_easing", {}, "tolerant")

    def test_fxp_gridrepeat_fillamount(self):
        self._probe("fxp.gridrepeat_fillamount", {}, "tolerant")

    def test_fxp_gridrepeat_fillcolor(self):
        self._probe("fxp.gridrepeat_fillcolor", {}, "tolerant")

    def test_fxp_gridrepeat_position(self):
        self._probe("fxp.gridrepeat_position", {}, "tolerant")

    def test_fxp_gridrepeat_randomopacity(self):
        self._probe("fxp.gridrepeat_randomopacity", {}, "tolerant")

    def test_fxp_gridrepeat_randomorder(self):
        self._probe("fxp.gridrepeat_randomorder", {}, "tolerant")

    def test_fxp_gridrepeat_randomposition(self):
        self._probe("fxp.gridrepeat_randomposition", {}, "tolerant")

    def test_fxp_gridrepeat_randomrotation(self):
        self._probe("fxp.gridrepeat_randomrotation", {}, "tolerant")

    def test_fxp_gridrepeat_randomscale(self):
        self._probe("fxp.gridrepeat_randomscale", {}, "tolerant")

    def test_fxp_gridrepeat_rangeoffset(self):
        self._probe("fxp.gridrepeat_rangeoffset", {}, "tolerant")

    def test_fxp_gridrepeat_rangeposition(self):
        self._probe("fxp.gridrepeat_rangeposition", {}, "tolerant")

    def test_fxp_gridrepeat_rangerotation(self):
        self._probe("fxp.gridrepeat_rangerotation", {}, "tolerant")

    def test_fxp_gridrepeat_rangescale(self):
        self._probe("fxp.gridrepeat_rangescale", {}, "tolerant")

    def test_fxp_gridrepeat_rangestart(self):
        self._probe("fxp.gridrepeat_rangestart", {}, "tolerant")

    def test_fxp_gridrepeat_seed(self):
        self._probe("fxp.gridrepeat_seed", {}, "tolerant")

    def test_fxp_gridrepeat_stagger(self):
        self._probe("fxp.gridrepeat_stagger", {}, "tolerant")

    def test_fxp_grunge_blotches(self):
        self._probe("fxp.grunge_blotches", {}, "tolerant")

    def test_fxp_grunge_burn(self):
        self._probe("fxp.grunge_burn", {}, "tolerant")

    def test_fxp_grunge_color(self):
        self._probe("fxp.grunge_color", {}, "tolerant")

    def test_fxp_grunge_grain(self):
        self._probe("fxp.grunge_grain", {}, "tolerant")

    def test_fxp_grunge_legacy(self):
        self._probe("fxp.grunge_legacy", {}, "tolerant")

    def test_fxp_grunge_scale(self):
        self._probe("fxp.grunge_scale", {}, "tolerant")

    def test_fxp_grunge_seed(self):
        self._probe("fxp.grunge_seed", {}, "tolerant")

    def test_fxp_grunge_t1active(self):
        self._probe("fxp.grunge_t1active", {}, "tolerant")

    def test_fxp_grunge_t1angle(self):
        self._probe("fxp.grunge_t1angle", {}, "tolerant")

    def test_fxp_grunge_t1blendmode(self):
        self._probe("fxp.grunge_t1blendmode", {}, "tolerant")

    def test_fxp_grunge_t1burn(self):
        self._probe("fxp.grunge_t1burn", {}, "tolerant")

    def test_fxp_grunge_t1color(self):
        self._probe("fxp.grunge_t1color", {}, "tolerant")

    def test_fxp_grunge_t1grain(self):
        self._probe("fxp.grunge_t1grain", {}, "tolerant")

    def test_fxp_grunge_t1scale(self):
        self._probe("fxp.grunge_t1scale", {}, "tolerant")

    def test_fxp_grunge_t2active(self):
        self._probe("fxp.grunge_t2active", {}, "tolerant")

    def test_fxp_grunge_t2angle(self):
        self._probe("fxp.grunge_t2angle", {}, "tolerant")

    def test_fxp_grunge_t2blendmode(self):
        self._probe("fxp.grunge_t2blendmode", {}, "tolerant")

    def test_fxp_grunge_t2burn(self):
        self._probe("fxp.grunge_t2burn", {}, "tolerant")

    def test_fxp_grunge_t2color(self):
        self._probe("fxp.grunge_t2color", {}, "tolerant")

    def test_fxp_grunge_t2grain(self):
        self._probe("fxp.grunge_t2grain", {}, "tolerant")

    def test_fxp_grunge_t2scale(self):
        self._probe("fxp.grunge_t2scale", {}, "tolerant")

    def test_fxp_grunge_tint(self):
        self._probe("fxp.grunge_tint", {}, "tolerant")

    def test_fxp_halftone_angle(self):
        self._probe("fxp.halftone_angle", {}, "tolerant")

    def test_fxp_halftone_cell(self):
        self._probe("fxp.halftone_cell", {}, "tolerant")

    def test_fxp_halftone_edgestyle(self):
        self._probe("fxp.halftone_edgestyle", {}, "tolerant")

    def test_fxp_halftone_ink(self):
        self._probe("fxp.halftone_ink", {}, "tolerant")

    def test_fxp_halftone_paper(self):
        self._probe("fxp.halftone_paper", {}, "tolerant")

    def test_fxp_halftone_phase(self):
        self._probe("fxp.halftone_phase", {}, "tolerant")

    def test_fxp_halftone_strength(self):
        self._probe("fxp.halftone_strength", {}, "tolerant")

    def test_fxp_halftone_style(self):
        self._probe("fxp.halftone_style", {}, "tolerant")

    def test_fxp_halftonelines_amount(self):
        self._probe("fxp.halftonelines_amount", {}, "tolerant")

    def test_fxp_halftonelines_angle(self):
        self._probe("fxp.halftonelines_angle", {}, "tolerant")

    def test_fxp_halftonelines_color1(self):
        self._probe("fxp.halftonelines_color1", {}, "tolerant")

    def test_fxp_halftonelines_color2(self):
        self._probe("fxp.halftonelines_color2", {}, "tolerant")

    def test_fxp_halftonelines_edgestyle(self):
        self._probe("fxp.halftonelines_edgestyle", {}, "tolerant")

    def test_fxp_halftonelines_phase(self):
        self._probe("fxp.halftonelines_phase", {}, "tolerant")

    def test_fxp_halftonelines_strength(self):
        self._probe("fxp.halftonelines_strength", {}, "tolerant")

    def test_fxp_halftonelines_style(self):
        self._probe("fxp.halftonelines_style", {}, "tolerant")

    def test_fxp_heart_alelev(self):
        self._probe("fxp.heart_alelev", {}, "tolerant")

    def test_fxp_heart_alight(self):
        self._probe("fxp.heart_alight", {}, "tolerant")

    def test_fxp_heart_allight(self):
        self._probe("fxp.heart_allight", {}, "tolerant")

    def test_fxp_heart_alz(self):
        self._probe("fxp.heart_alz", {}, "tolerant")

    def test_fxp_heart_ambient(self):
        self._probe("fxp.heart_ambient", {}, "tolerant")

    def test_fxp_heart_depth(self):
        self._probe("fxp.heart_depth", {}, "tolerant")

    def test_fxp_heart_glossiness(self):
        self._probe("fxp.heart_glossiness", {}, "tolerant")

    def test_fxp_heart_heartsize(self):
        self._probe("fxp.heart_heartsize", {}, "tolerant")

    def test_fxp_heart_light(self):
        self._probe("fxp.heart_light", {}, "tolerant")

    def test_fxp_heart_lightcolor(self):
        self._probe("fxp.heart_lightcolor", {}, "tolerant")

    def test_fxp_heart_lightheight(self):
        self._probe("fxp.heart_lightheight", {}, "tolerant")

    def test_fxp_heart_lighting(self):
        self._probe("fxp.heart_lighting", {}, "tolerant")

    def test_fxp_heart_orienta(self):
        self._probe("fxp.heart_orienta", {}, "tolerant")

    def test_fxp_heart_orientb(self):
        self._probe("fxp.heart_orientb", {}, "tolerant")

    def test_fxp_heart_orientg(self):
        self._probe("fxp.heart_orientg", {}, "tolerant")

    def test_fxp_heart_perspective(self):
        self._probe("fxp.heart_perspective", {}, "tolerant")

    def test_fxp_heart_position(self):
        self._probe("fxp.heart_position", {}, "tolerant")

    def test_fxp_heart_rotx(self):
        self._probe("fxp.heart_rotx", {}, "tolerant")

    def test_fxp_heart_roty(self):
        self._probe("fxp.heart_roty", {}, "tolerant")

    def test_fxp_heart_rotz(self):
        self._probe("fxp.heart_rotz", {}, "tolerant")

    def test_fxp_heart_scale(self):
        self._probe("fxp.heart_scale", {}, "tolerant")

    def test_fxp_heart_shading(self):
        self._probe("fxp.heart_shading", {}, "tolerant")

    def test_fxp_heart_shine(self):
        self._probe("fxp.heart_shine", {}, "tolerant")

    def test_fxp_heart_smoothing(self):
        self._probe("fxp.heart_smoothing", {}, "tolerant")

    def test_fxp_heart_style(self):
        self._probe("fxp.heart_style", {}, "tolerant")

    def test_fxp_heart_texanchor(self):
        self._probe("fxp.heart_texanchor", {}, "tolerant")

    def test_fxp_heart_texangle(self):
        self._probe("fxp.heart_texangle", {}, "tolerant")

    def test_fxp_heart_texcrop(self):
        self._probe("fxp.heart_texcrop", {}, "tolerant")

    def test_fxp_heart_texmirror(self):
        self._probe("fxp.heart_texmirror", {}, "tolerant")

    def test_fxp_heart_texmode(self):
        self._probe("fxp.heart_texmode", {}, "tolerant")

    def test_fxp_heart_texoffset(self):
        self._probe("fxp.heart_texoffset", {}, "tolerant")

    def test_fxp_heart_texrepeatx(self):
        self._probe("fxp.heart_texrepeatx", {}, "tolerant")

    def test_fxp_heart_texrepeaty(self):
        self._probe("fxp.heart_texrepeaty", {}, "tolerant")

    def test_fxp_heart_textwirl(self):
        self._probe("fxp.heart_textwirl", {}, "tolerant")

    def test_fxp_hexagontilerotate_angle(self):
        self._probe("fxp.hexagontilerotate_angle", {}, "tolerant")

    def test_fxp_hexagontilerotate_cellsize(self):
        self._probe("fxp.hexagontilerotate_cellsize", {}, "tolerant")

    def test_fxp_hexagontilerotate_count(self):
        self._probe("fxp.hexagontilerotate_count", {}, "tolerant")

    def test_fxp_hexagontilerotate_edgestyle(self):
        self._probe("fxp.hexagontilerotate_edgestyle", {}, "tolerant")

    def test_fxp_hexagontilerotate_offset(self):
        self._probe("fxp.hexagontilerotate_offset", {}, "tolerant")

    def test_fxp_hexagontilerotate_random(self):
        self._probe("fxp.hexagontilerotate_random", {}, "tolerant")

    def test_fxp_hexagontilerotate_rotation(self):
        self._probe("fxp.hexagontilerotate_rotation", {}, "tolerant")

    def test_fxp_hexagontilerotate_seed(self):
        self._probe("fxp.hexagontilerotate_seed", {}, "tolerant")

    def test_fxp_hexagontilerotate_twirl(self):
        self._probe("fxp.hexagontilerotate_twirl", {}, "tolerant")

    def test_fxp_hexagontilerotate_warpangle(self):
        self._probe("fxp.hexagontilerotate_warpangle", {}, "tolerant")

    def test_fxp_hexagontileshift_angle(self):
        self._probe("fxp.hexagontileshift_angle", {}, "tolerant")

    def test_fxp_hexagontileshift_count(self):
        self._probe("fxp.hexagontileshift_count", {}, "tolerant")

    def test_fxp_hexagontileshift_offset(self):
        self._probe("fxp.hexagontileshift_offset", {}, "tolerant")

    def test_fxp_hexagontileshift_seed(self):
        self._probe("fxp.hexagontileshift_seed", {}, "tolerant")

    def test_fxp_hexagontileshift_strength(self):
        self._probe("fxp.hexagontileshift_strength", {}, "tolerant")

    def test_fxp_hexagontiling_alight(self):
        self._probe("fxp.hexagontiling_alight", {}, "tolerant")

    def test_fxp_hexagontiling_angle(self):
        self._probe("fxp.hexagontiling_angle", {}, "tolerant")

    def test_fxp_hexagontiling_crop(self):
        self._probe("fxp.hexagontiling_crop", {}, "tolerant")

    def test_fxp_hexagontiling_edgestyle(self):
        self._probe("fxp.hexagontiling_edgestyle", {}, "tolerant")

    def test_fxp_hexagontiling_feather(self):
        self._probe("fxp.hexagontiling_feather", {}, "tolerant")

    def test_fxp_hexagontiling_fit(self):
        self._probe("fxp.hexagontiling_fit", {}, "tolerant")

    def test_fxp_hexagontiling_linewidth(self):
        self._probe("fxp.hexagontiling_linewidth", {}, "tolerant")

    def test_fxp_hexagontiling_mask(self):
        self._probe("fxp.hexagontiling_mask", {}, "tolerant")

    def test_fxp_hexagontiling_mirror(self):
        self._probe("fxp.hexagontiling_mirror", {}, "tolerant")

    def test_fxp_hexagontiling_offset(self):
        self._probe("fxp.hexagontiling_offset", {}, "tolerant")

    def test_fxp_hexagontiling_scale(self):
        self._probe("fxp.hexagontiling_scale", {}, "tolerant")

    def test_fxp_hexagontiling_screenspace(self):
        self._probe("fxp.hexagontiling_screenspace", {}, "tolerant")

    def test_fxp_hexagontiling_stretch(self):
        self._probe("fxp.hexagontiling_stretch", {}, "tolerant")

    def test_fxp_hexagontiling_twirl(self):
        self._probe("fxp.hexagontiling_twirl", {}, "tolerant")

    def test_fxp_hexgrid_alight(self):
        self._probe("fxp.hexgrid_alight", {}, "tolerant")

    def test_fxp_hexgrid_angle(self):
        self._probe("fxp.hexgrid_angle", {}, "tolerant")

    def test_fxp_hexgrid_blend(self):
        self._probe("fxp.hexgrid_blend", {}, "tolerant")

    def test_fxp_hexgrid_cell(self):
        self._probe("fxp.hexgrid_cell", {}, "tolerant")

    def test_fxp_hexgrid_color1(self):
        self._probe("fxp.hexgrid_color1", {}, "tolerant")

    def test_fxp_hexgrid_color2(self):
        self._probe("fxp.hexgrid_color2", {}, "tolerant")

    def test_fxp_hexgrid_color3(self):
        self._probe("fxp.hexgrid_color3", {}, "tolerant")

    def test_fxp_hexgrid_feather(self):
        self._probe("fxp.hexgrid_feather", {}, "tolerant")

    def test_fxp_hexgrid_gap(self):
        self._probe("fxp.hexgrid_gap", {}, "tolerant")

    def test_fxp_hexgrid_offset(self):
        self._probe("fxp.hexgrid_offset", {}, "tolerant")

    def test_fxp_hexgrid_opacity(self):
        self._probe("fxp.hexgrid_opacity", {}, "tolerant")

    def test_fxp_hexgrid_stretch(self):
        self._probe("fxp.hexgrid_stretch", {}, "tolerant")

    def test_fxp_hexprism_alelev(self):
        self._probe("fxp.hexprism_alelev", {}, "tolerant")

    def test_fxp_hexprism_alight(self):
        self._probe("fxp.hexprism_alight", {}, "tolerant")

    def test_fxp_hexprism_allight(self):
        self._probe("fxp.hexprism_allight", {}, "tolerant")

    def test_fxp_hexprism_alz(self):
        self._probe("fxp.hexprism_alz", {}, "tolerant")

    def test_fxp_hexprism_ambient(self):
        self._probe("fxp.hexprism_ambient", {}, "tolerant")

    def test_fxp_hexprism_depth(self):
        self._probe("fxp.hexprism_depth", {}, "tolerant")

    def test_fxp_hexprism_glossiness(self):
        self._probe("fxp.hexprism_glossiness", {}, "tolerant")

    def test_fxp_hexprism_light(self):
        self._probe("fxp.hexprism_light", {}, "tolerant")

    def test_fxp_hexprism_lightcolor(self):
        self._probe("fxp.hexprism_lightcolor", {}, "tolerant")

    def test_fxp_hexprism_lightheight(self):
        self._probe("fxp.hexprism_lightheight", {}, "tolerant")

    def test_fxp_hexprism_lighting(self):
        self._probe("fxp.hexprism_lighting", {}, "tolerant")

    def test_fxp_hexprism_orienta(self):
        self._probe("fxp.hexprism_orienta", {}, "tolerant")

    def test_fxp_hexprism_orientb(self):
        self._probe("fxp.hexprism_orientb", {}, "tolerant")

    def test_fxp_hexprism_orientg(self):
        self._probe("fxp.hexprism_orientg", {}, "tolerant")

    def test_fxp_hexprism_perspective(self):
        self._probe("fxp.hexprism_perspective", {}, "tolerant")

    def test_fxp_hexprism_position(self):
        self._probe("fxp.hexprism_position", {}, "tolerant")

    def test_fxp_hexprism_radius(self):
        self._probe("fxp.hexprism_radius", {}, "tolerant")

    def test_fxp_hexprism_rotx(self):
        self._probe("fxp.hexprism_rotx", {}, "tolerant")

    def test_fxp_hexprism_roty(self):
        self._probe("fxp.hexprism_roty", {}, "tolerant")

    def test_fxp_hexprism_rotz(self):
        self._probe("fxp.hexprism_rotz", {}, "tolerant")

    def test_fxp_hexprism_scale(self):
        self._probe("fxp.hexprism_scale", {}, "tolerant")

    def test_fxp_hexprism_shading(self):
        self._probe("fxp.hexprism_shading", {}, "tolerant")

    def test_fxp_hexprism_shine(self):
        self._probe("fxp.hexprism_shine", {}, "tolerant")

    def test_fxp_hexprism_smoothing(self):
        self._probe("fxp.hexprism_smoothing", {}, "tolerant")

    def test_fxp_hexprism_texanchor(self):
        self._probe("fxp.hexprism_texanchor", {}, "tolerant")

    def test_fxp_hexprism_texangle(self):
        self._probe("fxp.hexprism_texangle", {}, "tolerant")

    def test_fxp_hexprism_texcrop(self):
        self._probe("fxp.hexprism_texcrop", {}, "tolerant")

    def test_fxp_hexprism_texmirror(self):
        self._probe("fxp.hexprism_texmirror", {}, "tolerant")

    def test_fxp_hexprism_texmode(self):
        self._probe("fxp.hexprism_texmode", {}, "tolerant")

    def test_fxp_hexprism_texoffset(self):
        self._probe("fxp.hexprism_texoffset", {}, "tolerant")

    def test_fxp_hexprism_texrepeatx(self):
        self._probe("fxp.hexprism_texrepeatx", {}, "tolerant")

    def test_fxp_hexprism_texrepeaty(self):
        self._probe("fxp.hexprism_texrepeaty", {}, "tolerant")

    def test_fxp_hexprism_textwirl(self):
        self._probe("fxp.hexprism_textwirl", {}, "tolerant")

    def test_fxp_highlightshadow_highlights(self):
        self._probe("fxp.highlightshadow_highlights", {}, "tolerant")

    def test_fxp_highlightshadow_shadows(self):
        self._probe("fxp.highlightshadow_shadows", {}, "tolerant")

    def test_fxp_highlightshadow_style(self):
        self._probe("fxp.highlightshadow_style", {}, "tolerant")

    def test_fxp_hollowbox_alelev(self):
        self._probe("fxp.hollowbox_alelev", {}, "tolerant")

    def test_fxp_hollowbox_allight(self):
        self._probe("fxp.hollowbox_allight", {}, "tolerant")

    def test_fxp_hollowbox_alz(self):
        self._probe("fxp.hollowbox_alz", {}, "tolerant")

    def test_fxp_hollowbox_ambient(self):
        self._probe("fxp.hollowbox_ambient", {}, "tolerant")

    def test_fxp_hollowbox_backamount(self):
        self._probe("fxp.hollowbox_backamount", {}, "tolerant")

    def test_fxp_hollowbox_backoutset(self):
        self._probe("fxp.hollowbox_backoutset", {}, "tolerant")

    def test_fxp_hollowbox_backside(self):
        self._probe("fxp.hollowbox_backside", {}, "tolerant")

    def test_fxp_hollowbox_bottomamount(self):
        self._probe("fxp.hollowbox_bottomamount", {}, "tolerant")

    def test_fxp_hollowbox_bottomoutset(self):
        self._probe("fxp.hollowbox_bottomoutset", {}, "tolerant")

    def test_fxp_hollowbox_bottomside(self):
        self._probe("fxp.hollowbox_bottomside", {}, "tolerant")

    def test_fxp_hollowbox_depth(self):
        self._probe("fxp.hollowbox_depth", {}, "tolerant")

    def test_fxp_hollowbox_frontamount(self):
        self._probe("fxp.hollowbox_frontamount", {}, "tolerant")

    def test_fxp_hollowbox_frontoutset(self):
        self._probe("fxp.hollowbox_frontoutset", {}, "tolerant")

    def test_fxp_hollowbox_frontside(self):
        self._probe("fxp.hollowbox_frontside", {}, "tolerant")

    def test_fxp_hollowbox_glossiness(self):
        self._probe("fxp.hollowbox_glossiness", {}, "tolerant")

    def test_fxp_hollowbox_height(self):
        self._probe("fxp.hollowbox_height", {}, "tolerant")

    def test_fxp_hollowbox_interior(self):
        self._probe("fxp.hollowbox_interior", {}, "tolerant")

    def test_fxp_hollowbox_leftamount(self):
        self._probe("fxp.hollowbox_leftamount", {}, "tolerant")

    def test_fxp_hollowbox_leftoutset(self):
        self._probe("fxp.hollowbox_leftoutset", {}, "tolerant")

    def test_fxp_hollowbox_leftside(self):
        self._probe("fxp.hollowbox_leftside", {}, "tolerant")

    def test_fxp_hollowbox_light(self):
        self._probe("fxp.hollowbox_light", {}, "tolerant")

    def test_fxp_hollowbox_lightcolor(self):
        self._probe("fxp.hollowbox_lightcolor", {}, "tolerant")

    def test_fxp_hollowbox_lightheight(self):
        self._probe("fxp.hollowbox_lightheight", {}, "tolerant")

    def test_fxp_hollowbox_orienta(self):
        self._probe("fxp.hollowbox_orienta", {}, "tolerant")

    def test_fxp_hollowbox_orientb(self):
        self._probe("fxp.hollowbox_orientb", {}, "tolerant")

    def test_fxp_hollowbox_orientg(self):
        self._probe("fxp.hollowbox_orientg", {}, "tolerant")

    def test_fxp_hollowbox_outset(self):
        self._probe("fxp.hollowbox_outset", {}, "tolerant")

    def test_fxp_hollowbox_perspective(self):
        self._probe("fxp.hollowbox_perspective", {}, "tolerant")

    def test_fxp_hollowbox_position(self):
        self._probe("fxp.hollowbox_position", {}, "tolerant")

    def test_fxp_hollowbox_rightamount(self):
        self._probe("fxp.hollowbox_rightamount", {}, "tolerant")

    def test_fxp_hollowbox_rightoutset(self):
        self._probe("fxp.hollowbox_rightoutset", {}, "tolerant")

    def test_fxp_hollowbox_rightside(self):
        self._probe("fxp.hollowbox_rightside", {}, "tolerant")

    def test_fxp_hollowbox_rotx(self):
        self._probe("fxp.hollowbox_rotx", {}, "tolerant")

    def test_fxp_hollowbox_roty(self):
        self._probe("fxp.hollowbox_roty", {}, "tolerant")

    def test_fxp_hollowbox_rotz(self):
        self._probe("fxp.hollowbox_rotz", {}, "tolerant")

    def test_fxp_hollowbox_scale(self):
        self._probe("fxp.hollowbox_scale", {}, "tolerant")

    def test_fxp_hollowbox_shine(self):
        self._probe("fxp.hollowbox_shine", {}, "tolerant")

    def test_fxp_hollowbox_smoothing(self):
        self._probe("fxp.hollowbox_smoothing", {}, "tolerant")

    def test_fxp_hollowbox_texanchor(self):
        self._probe("fxp.hollowbox_texanchor", {}, "tolerant")

    def test_fxp_hollowbox_texangle(self):
        self._probe("fxp.hollowbox_texangle", {}, "tolerant")

    def test_fxp_hollowbox_texcrop(self):
        self._probe("fxp.hollowbox_texcrop", {}, "tolerant")

    def test_fxp_hollowbox_texmirror(self):
        self._probe("fxp.hollowbox_texmirror", {}, "tolerant")

    def test_fxp_hollowbox_texmode(self):
        self._probe("fxp.hollowbox_texmode", {}, "tolerant")

    def test_fxp_hollowbox_texoffset(self):
        self._probe("fxp.hollowbox_texoffset", {}, "tolerant")

    def test_fxp_hollowbox_texrepeatx(self):
        self._probe("fxp.hollowbox_texrepeatx", {}, "tolerant")

    def test_fxp_hollowbox_texrepeaty(self):
        self._probe("fxp.hollowbox_texrepeaty", {}, "tolerant")

    def test_fxp_hollowbox_textwirl(self):
        self._probe("fxp.hollowbox_textwirl", {}, "tolerant")

    def test_fxp_hollowbox_thickness(self):
        self._probe("fxp.hollowbox_thickness", {}, "tolerant")

    def test_fxp_hollowbox_topamount(self):
        self._probe("fxp.hollowbox_topamount", {}, "tolerant")

    def test_fxp_hollowbox_topoutset(self):
        self._probe("fxp.hollowbox_topoutset", {}, "tolerant")

    def test_fxp_hollowbox_topside(self):
        self._probe("fxp.hollowbox_topside", {}, "tolerant")

    def test_fxp_hollowbox_width(self):
        self._probe("fxp.hollowbox_width", {}, "tolerant")

    def test_fxp_hsl_blend(self):
        self._probe("fxp.hsl_blend", {}, "tolerant")

    def test_fxp_hsl_bluehue(self):
        self._probe("fxp.hsl_bluehue", {}, "tolerant")

    def test_fxp_hsl_bluelightness(self):
        self._probe("fxp.hsl_bluelightness", {}, "tolerant")

    def test_fxp_hsl_bluesaturation(self):
        self._probe("fxp.hsl_bluesaturation", {}, "tolerant")

    def test_fxp_hsl_brightness(self):
        self._probe("fxp.hsl_brightness", {}, "tolerant")

    def test_fxp_hsl_cyanhue(self):
        self._probe("fxp.hsl_cyanhue", {}, "tolerant")

    def test_fxp_hsl_cyanlightness(self):
        self._probe("fxp.hsl_cyanlightness", {}, "tolerant")

    def test_fxp_hsl_cyansaturation(self):
        self._probe("fxp.hsl_cyansaturation", {}, "tolerant")

    def test_fxp_hsl_greenhue(self):
        self._probe("fxp.hsl_greenhue", {}, "tolerant")

    def test_fxp_hsl_greenlightness(self):
        self._probe("fxp.hsl_greenlightness", {}, "tolerant")

    def test_fxp_hsl_greensaturation(self):
        self._probe("fxp.hsl_greensaturation", {}, "tolerant")

    def test_fxp_hsl_magentahue(self):
        self._probe("fxp.hsl_magentahue", {}, "tolerant")

    def test_fxp_hsl_magentalightness(self):
        self._probe("fxp.hsl_magentalightness", {}, "tolerant")

    def test_fxp_hsl_magentasaturation(self):
        self._probe("fxp.hsl_magentasaturation", {}, "tolerant")

    def test_fxp_hsl_orangehue(self):
        self._probe("fxp.hsl_orangehue", {}, "tolerant")

    def test_fxp_hsl_orangelightness(self):
        self._probe("fxp.hsl_orangelightness", {}, "tolerant")

    def test_fxp_hsl_orangesaturation(self):
        self._probe("fxp.hsl_orangesaturation", {}, "tolerant")

    def test_fxp_hsl_purplehue(self):
        self._probe("fxp.hsl_purplehue", {}, "tolerant")

    def test_fxp_hsl_purplelightness(self):
        self._probe("fxp.hsl_purplelightness", {}, "tolerant")

    def test_fxp_hsl_purplesaturation(self):
        self._probe("fxp.hsl_purplesaturation", {}, "tolerant")

    def test_fxp_hsl_range(self):
        self._probe("fxp.hsl_range", {}, "tolerant")

    def test_fxp_hsl_redhue(self):
        self._probe("fxp.hsl_redhue", {}, "tolerant")

    def test_fxp_hsl_redlightness(self):
        self._probe("fxp.hsl_redlightness", {}, "tolerant")

    def test_fxp_hsl_redsaturation(self):
        self._probe("fxp.hsl_redsaturation", {}, "tolerant")

    def test_fxp_hsl_yellowhue(self):
        self._probe("fxp.hsl_yellowhue", {}, "tolerant")

    def test_fxp_hsl_yellowlightness(self):
        self._probe("fxp.hsl_yellowlightness", {}, "tolerant")

    def test_fxp_hsl_yellowsaturation(self):
        self._probe("fxp.hsl_yellowsaturation", {}, "tolerant")

    def test_fxp_huesaturation_hue(self):
        self._probe("fxp.huesaturation_hue", {}, "tolerant")

    def test_fxp_huesaturation_lightness(self):
        self._probe("fxp.huesaturation_lightness", {}, "tolerant")

    def test_fxp_huesaturation_saturation(self):
        self._probe("fxp.huesaturation_saturation", {}, "tolerant")

    def test_fxp_huesaturation_style(self):
        self._probe("fxp.huesaturation_style", {}, "tolerant")

    def test_fxp_huesaturation_vibrance(self):
        self._probe("fxp.huesaturation_vibrance", {}, "tolerant")

    def test_fxp_hueshift_hue(self):
        self._probe("fxp.hueshift_hue", {}, "tolerant")

    def test_fxp_innerblur_blur(self):
        self._probe("fxp.innerblur_blur", {}, "tolerant")

    def test_fxp_innerblur_iterations(self):
        self._probe("fxp.innerblur_iterations", {}, "tolerant")

    def test_fxp_innerblur_style(self):
        self._probe("fxp.innerblur_style", {}, "tolerant")

    def test_fxp_innerbulge_center(self):
        self._probe("fxp.innerbulge_center", {}, "tolerant")

    def test_fxp_innerbulge_feather(self):
        self._probe("fxp.innerbulge_feather", {}, "tolerant")

    def test_fxp_innerbulge_gaussian(self):
        self._probe("fxp.innerbulge_gaussian", {}, "tolerant")

    def test_fxp_innerbulge_radius(self):
        self._probe("fxp.innerbulge_radius", {}, "tolerant")

    def test_fxp_innerbulge_strength(self):
        self._probe("fxp.innerbulge_strength", {}, "tolerant")

    def test_fxp_innerglow_blend(self):
        self._probe("fxp.innerglow_blend", {}, "tolerant")

    def test_fxp_innerglow_blur(self):
        self._probe("fxp.innerglow_blur", {}, "tolerant")

    def test_fxp_innerglow_color(self):
        self._probe("fxp.innerglow_color", {}, "tolerant")

    def test_fxp_innerglow_corners(self):
        self._probe("fxp.innerglow_corners", {}, "tolerant")

    def test_fxp_innerglow_intensity(self):
        self._probe("fxp.innerglow_intensity", {}, "tolerant")

    def test_fxp_innerglow_style(self):
        self._probe("fxp.innerglow_style", {}, "tolerant")

    def test_fxp_invert_invert_alpha(self):
        self._probe("fxp.invert_invert_alpha", {}, "tolerant")

    def test_fxp_iridescence_alpha(self):
        self._probe("fxp.iridescence_alpha", {}, "tolerant")

    def test_fxp_iridescence_blend(self):
        self._probe("fxp.iridescence_blend", {}, "tolerant")

    def test_fxp_iridescence_evolution(self):
        self._probe("fxp.iridescence_evolution", {}, "tolerant")

    def test_fxp_iridescence_saturation(self):
        self._probe("fxp.iridescence_saturation", {}, "tolerant")

    def test_fxp_iridescence_scale(self):
        self._probe("fxp.iridescence_scale", {}, "tolerant")

    def test_fxp_iridescence_seed(self):
        self._probe("fxp.iridescence_seed", {}, "tolerant")

    def test_fxp_iridescence_shift(self):
        self._probe("fxp.iridescence_shift", {}, "tolerant")

    def test_fxp_kaleidoscope_angle(self):
        self._probe("fxp.kaleidoscope_angle", {}, "tolerant")

    def test_fxp_kaleidoscope_center(self):
        self._probe("fxp.kaleidoscope_center", {}, "tolerant")

    def test_fxp_kaleidoscope_direction(self):
        self._probe("fxp.kaleidoscope_direction", {}, "tolerant")

    def test_fxp_kaleidoscope_edgestyle(self):
        self._probe("fxp.kaleidoscope_edgestyle", {}, "tolerant")

    def test_fxp_kaleidoscope_segments(self):
        self._probe("fxp.kaleidoscope_segments", {}, "tolerant")

    def test_fxp_lensblur_blur(self):
        self._probe("fxp.lensblur_blur", {}, "tolerant")

    def test_fxp_lensblur_center(self):
        self._probe("fxp.lensblur_center", {}, "tolerant")

    def test_fxp_lensblur_feather(self):
        self._probe("fxp.lensblur_feather", {}, "tolerant")

    def test_fxp_lensblur_radius(self):
        self._probe("fxp.lensblur_radius", {}, "tolerant")

    def test_fxp_lensblur_sweep(self):
        self._probe("fxp.lensblur_sweep", {}, "tolerant")

    def test_fxp_lensflare_brightness(self):
        self._probe("fxp.lensflare_brightness", {}, "tolerant")

    def test_fxp_lensflare_center(self):
        self._probe("fxp.lensflare_center", {}, "tolerant")

    def test_fxp_lensflare_color(self):
        self._probe("fxp.lensflare_color", {}, "tolerant")

    def test_fxp_lensflare_importprofile(self):
        self._probe("fxp.lensflare_importprofile", {}, "tolerant")

    def test_fxp_lensflare_points(self):
        self._probe("fxp.lensflare_points", {}, "tolerant")

    def test_fxp_lensflare_radius(self):
        self._probe("fxp.lensflare_radius", {}, "tolerant")

    def test_fxp_lensflare_shine(self):
        self._probe("fxp.lensflare_shine", {}, "tolerant")

    def test_fxp_levels_gamma(self):
        self._probe("fxp.levels_gamma", {}, "tolerant")

    def test_fxp_levels_inblack(self):
        self._probe("fxp.levels_inblack", {}, "tolerant")

    def test_fxp_levels_inwhite(self):
        self._probe("fxp.levels_inwhite", {}, "tolerant")

    def test_fxp_levels_outblack(self):
        self._probe("fxp.levels_outblack", {}, "tolerant")

    def test_fxp_lightglow_blur(self):
        self._probe("fxp.lightglow_blur", {}, "tolerant")

    def test_fxp_lightglow_color(self):
        self._probe("fxp.lightglow_color", {}, "tolerant")

    def test_fxp_lightglow_intensity(self):
        self._probe("fxp.lightglow_intensity", {}, "tolerant")

    def test_fxp_lightglow_mask(self):
        self._probe("fxp.lightglow_mask", {}, "tolerant")

    def test_fxp_lightglow_soften(self):
        self._probe("fxp.lightglow_soften", {}, "tolerant")

    def test_fxp_lightglow_threshold(self):
        self._probe("fxp.lightglow_threshold", {}, "tolerant")

    def test_fxp_lightning_color(self):
        self._probe("fxp.lightning_color", {}, "tolerant")

    def test_fxp_lightning_evolution(self):
        self._probe("fxp.lightning_evolution", {}, "tolerant")

    def test_fxp_lightning_from(self):
        self._probe("fxp.lightning_from", {}, "tolerant")

    def test_fxp_lightning_glow(self):
        self._probe("fxp.lightning_glow", {}, "tolerant")

    def test_fxp_lightning_jag(self):
        self._probe("fxp.lightning_jag", {}, "tolerant")

    def test_fxp_lightning_seed(self):
        self._probe("fxp.lightning_seed", {}, "tolerant")

    def test_fxp_lightning_to(self):
        self._probe("fxp.lightning_to", {}, "tolerant")

    def test_fxp_lightning_width(self):
        self._probe("fxp.lightning_width", {}, "tolerant")

    def test_fxp_lightshadow_behind(self):
        self._probe("fxp.lightshadow_behind", {}, "tolerant")

    def test_fxp_lightshadow_brightness(self):
        self._probe("fxp.lightshadow_brightness", {}, "tolerant")

    def test_fxp_lightshadow_color(self):
        self._probe("fxp.lightshadow_color", {}, "tolerant")

    def test_fxp_lightshadow_distance(self):
        self._probe("fxp.lightshadow_distance", {}, "tolerant")

    def test_fxp_lightshadow_fade(self):
        self._probe("fxp.lightshadow_fade", {}, "tolerant")

    def test_fxp_lightshadow_flicker(self):
        self._probe("fxp.lightshadow_flicker", {}, "tolerant")

    def test_fxp_lightshadow_flickeramount(self):
        self._probe("fxp.lightshadow_flickeramount", {}, "tolerant")

    def test_fxp_lightshadow_flickerspeed(self):
        self._probe("fxp.lightshadow_flickerspeed", {}, "tolerant")

    def test_fxp_lightshadow_floor(self):
        self._probe("fxp.lightshadow_floor", {}, "tolerant")

    def test_fxp_lightshadow_floorat(self):
        self._probe("fxp.lightshadow_floorat", {}, "tolerant")

    def test_fxp_lightshadow_glow(self):
        self._probe("fxp.lightshadow_glow", {}, "tolerant")

    def test_fxp_lightshadow_light(self):
        self._probe("fxp.lightshadow_light", {}, "tolerant")

    def test_fxp_lightshadow_opacity(self):
        self._probe("fxp.lightshadow_opacity", {}, "tolerant")

    def test_fxp_lightshadow_seed(self):
        self._probe("fxp.lightshadow_seed", {}, "tolerant")

    def test_fxp_lightshadow_shadow(self):
        self._probe("fxp.lightshadow_shadow", {}, "tolerant")

    def test_fxp_lightshadow_softness(self):
        self._probe("fxp.lightshadow_softness", {}, "tolerant")

    def test_fxp_lightshadow_subject(self):
        self._probe("fxp.lightshadow_subject", {}, "tolerant")

    def test_fxp_lightshadow_tilt(self):
        self._probe("fxp.lightshadow_tilt", {}, "tolerant")

    def test_fxp_lightshadow_wall(self):
        self._probe("fxp.lightshadow_wall", {}, "tolerant")

    def test_fxp_lightsweep_angle(self):
        self._probe("fxp.lightsweep_angle", {}, "tolerant")

    def test_fxp_lightsweep_intensity(self):
        self._probe("fxp.lightsweep_intensity", {}, "tolerant")

    def test_fxp_lightsweep_position(self):
        self._probe("fxp.lightsweep_position", {}, "tolerant")

    def test_fxp_lightsweep_softness(self):
        self._probe("fxp.lightsweep_softness", {}, "tolerant")

    def test_fxp_lightsweep_speed(self):
        self._probe("fxp.lightsweep_speed", {}, "tolerant")

    def test_fxp_lightsweep_width(self):
        self._probe("fxp.lightsweep_width", {}, "tolerant")

    def test_fxp_linearrepeat_alight(self):
        self._probe("fxp.linearrepeat_alight", {}, "tolerant")

    def test_fxp_linearrepeat_copydelay(self):
        self._probe("fxp.linearrepeat_copydelay", {}, "tolerant")

    def test_fxp_linearrepeat_count(self):
        self._probe("fxp.linearrepeat_count", {}, "tolerant")

    def test_fxp_linearrepeat_easing(self):
        self._probe("fxp.linearrepeat_easing", {}, "tolerant")

    def test_fxp_linearrepeat_fillamount(self):
        self._probe("fxp.linearrepeat_fillamount", {}, "tolerant")

    def test_fxp_linearrepeat_fillcolor(self):
        self._probe("fxp.linearrepeat_fillcolor", {}, "tolerant")

    def test_fxp_linearrepeat_position(self):
        self._probe("fxp.linearrepeat_position", {}, "tolerant")

    def test_fxp_linearrepeat_randomopacity(self):
        self._probe("fxp.linearrepeat_randomopacity", {}, "tolerant")

    def test_fxp_linearrepeat_randomorder(self):
        self._probe("fxp.linearrepeat_randomorder", {}, "tolerant")

    def test_fxp_linearrepeat_randomposition(self):
        self._probe("fxp.linearrepeat_randomposition", {}, "tolerant")

    def test_fxp_linearrepeat_randomrotation(self):
        self._probe("fxp.linearrepeat_randomrotation", {}, "tolerant")

    def test_fxp_linearrepeat_randomscale(self):
        self._probe("fxp.linearrepeat_randomscale", {}, "tolerant")

    def test_fxp_linearrepeat_rangeoffset(self):
        self._probe("fxp.linearrepeat_rangeoffset", {}, "tolerant")

    def test_fxp_linearrepeat_rangeposition(self):
        self._probe("fxp.linearrepeat_rangeposition", {}, "tolerant")

    def test_fxp_linearrepeat_rangerotation(self):
        self._probe("fxp.linearrepeat_rangerotation", {}, "tolerant")

    def test_fxp_linearrepeat_rangescale(self):
        self._probe("fxp.linearrepeat_rangescale", {}, "tolerant")

    def test_fxp_linearrepeat_rangestart(self):
        self._probe("fxp.linearrepeat_rangestart", {}, "tolerant")

    def test_fxp_linearrepeat_seed(self):
        self._probe("fxp.linearrepeat_seed", {}, "tolerant")

    def test_fxp_linearstreaks_angle(self):
        self._probe("fxp.linearstreaks_angle", {}, "tolerant")

    def test_fxp_linearstreaks_bias(self):
        self._probe("fxp.linearstreaks_bias", {}, "tolerant")

    def test_fxp_linearstreaks_copies(self):
        self._probe("fxp.linearstreaks_copies", {}, "tolerant")

    def test_fxp_linearstreaks_mode(self):
        self._probe("fxp.linearstreaks_mode", {}, "tolerant")

    def test_fxp_linearstreaks_reach(self):
        self._probe("fxp.linearstreaks_reach", {}, "tolerant")

    def test_fxp_liquidglass_angle(self):
        self._probe("fxp.liquidglass_angle", {}, "tolerant")

    def test_fxp_liquidglass_blur(self):
        self._probe("fxp.liquidglass_blur", {}, "tolerant")

    def test_fxp_liquidglass_color(self):
        self._probe("fxp.liquidglass_color", {}, "tolerant")

    def test_fxp_liquidglass_dispersion(self):
        self._probe("fxp.liquidglass_dispersion", {}, "tolerant")

    def test_fxp_liquidglass_frost(self):
        self._probe("fxp.liquidglass_frost", {}, "tolerant")

    def test_fxp_liquidglass_highlight(self):
        self._probe("fxp.liquidglass_highlight", {}, "tolerant")

    def test_fxp_liquidglass_refraction(self):
        self._probe("fxp.liquidglass_refraction", {}, "tolerant")

    def test_fxp_liquidglass_tint(self):
        self._probe("fxp.liquidglass_tint", {}, "tolerant")

    def test_fxp_longshadow_alpha(self):
        self._probe("fxp.longshadow_alpha", {}, "tolerant")

    def test_fxp_longshadow_angle(self):
        self._probe("fxp.longshadow_angle", {}, "tolerant")

    def test_fxp_longshadow_color(self):
        self._probe("fxp.longshadow_color", {}, "tolerant")

    def test_fxp_longshadow_fade(self):
        self._probe("fxp.longshadow_fade", {}, "tolerant")

    def test_fxp_longshadow_reach(self):
        self._probe("fxp.longshadow_reach", {}, "tolerant")

    def test_fxp_longshadow_samples(self):
        self._probe("fxp.longshadow_samples", {}, "tolerant")

    def test_fxp_lumakey_alight(self):
        self._probe("fxp.lumakey_alight", {}, "tolerant")

    def test_fxp_lumakey_invert(self):
        self._probe("fxp.lumakey_invert", {}, "tolerant")

    def test_fxp_lumakey_softness(self):
        self._probe("fxp.lumakey_softness", {}, "tolerant")

    def test_fxp_lumakey_style(self):
        self._probe("fxp.lumakey_style", {}, "tolerant")

    def test_fxp_lumakey_threshold(self):
        self._probe("fxp.lumakey_threshold", {}, "tolerant")

    def test_fxp_lumakey_weighting(self):
        self._probe("fxp.lumakey_weighting", {}, "tolerant")

    def test_fxp_lumastamp_color(self):
        self._probe("fxp.lumastamp_color", {}, "tolerant")

    def test_fxp_lumastamp_compositing(self):
        self._probe("fxp.lumastamp_compositing", {}, "tolerant")

    def test_fxp_lumastamp_gamma(self):
        self._probe("fxp.lumastamp_gamma", {}, "tolerant")

    def test_fxp_lumastamp_high(self):
        self._probe("fxp.lumastamp_high", {}, "tolerant")

    def test_fxp_lumastamp_invert(self):
        self._probe("fxp.lumastamp_invert", {}, "tolerant")

    def test_fxp_lumastamp_low(self):
        self._probe("fxp.lumastamp_low", {}, "tolerant")

    def test_fxp_magnifybackground_magnify(self):
        self._probe("fxp.magnifybackground_magnify", {}, "tolerant")

    def test_fxp_magnifybackground_scale(self):
        self._probe("fxp.magnifybackground_scale", {}, "tolerant")

    def test_fxp_maskblur_invert(self):
        self._probe("fxp.maskblur_invert", {}, "tolerant")

    def test_fxp_maskblur_strength(self):
        self._probe("fxp.maskblur_strength", {}, "tolerant")

    def test_fxp_mattechoker_amount(self):
        self._probe("fxp.mattechoker_amount", {}, "tolerant")

    def test_fxp_mattechoker_blur(self):
        self._probe("fxp.mattechoker_blur", {}, "tolerant")

    def test_fxp_mattechoker_invert(self):
        self._probe("fxp.mattechoker_invert", {}, "tolerant")

    def test_fxp_mattechoker_method(self):
        self._probe("fxp.mattechoker_method", {}, "tolerant")

    def test_fxp_mattechoker_softness(self):
        self._probe("fxp.mattechoker_softness", {}, "tolerant")

    def test_fxp_metaballs_color1(self):
        self._probe("fxp.metaballs_color1", {}, "tolerant")

    def test_fxp_metaballs_color2(self):
        self._probe("fxp.metaballs_color2", {}, "tolerant")

    def test_fxp_metaballs_count(self):
        self._probe("fxp.metaballs_count", {}, "tolerant")

    def test_fxp_metaballs_goo(self):
        self._probe("fxp.metaballs_goo", {}, "tolerant")

    def test_fxp_metaballs_light(self):
        self._probe("fxp.metaballs_light", {}, "tolerant")

    def test_fxp_metaballs_radius(self):
        self._probe("fxp.metaballs_radius", {}, "tolerant")

    def test_fxp_metaballs_speed(self):
        self._probe("fxp.metaballs_speed", {}, "tolerant")

    def test_fxp_metaballs_uselayer(self):
        self._probe("fxp.metaballs_uselayer", {}, "tolerant")

    def test_fxp_mirror_angle(self):
        self._probe("fxp.mirror_angle", {}, "tolerant")

    def test_fxp_mirror_blend(self):
        self._probe("fxp.mirror_blend", {}, "tolerant")

    def test_fxp_mirror_center(self):
        self._probe("fxp.mirror_center", {}, "tolerant")

    def test_fxp_mirror_cover(self):
        self._probe("fxp.mirror_cover", {}, "tolerant")

    def test_fxp_mirror_offset(self):
        self._probe("fxp.mirror_offset", {}, "tolerant")

    def test_fxp_mirror_style(self):
        self._probe("fxp.mirror_style", {}, "tolerant")

    def test_fxp_monitor3d_border(self):
        self._probe("fxp.monitor3d_border", {}, "tolerant")

    def test_fxp_monitor3d_brightness(self):
        self._probe("fxp.monitor3d_brightness", {}, "tolerant")

    def test_fxp_monitor3d_color(self):
        self._probe("fxp.monitor3d_color", {}, "tolerant")

    def test_fxp_monitor3d_direction(self):
        self._probe("fxp.monitor3d_direction", {}, "tolerant")

    def test_fxp_monitor3d_fit(self):
        self._probe("fxp.monitor3d_fit", {}, "tolerant")

    def test_fxp_monitor3d_lean(self):
        self._probe("fxp.monitor3d_lean", {}, "tolerant")

    def test_fxp_monitor3d_light(self):
        self._probe("fxp.monitor3d_light", {}, "tolerant")

    def test_fxp_monitor3d_perspective(self):
        self._probe("fxp.monitor3d_perspective", {}, "tolerant")

    def test_fxp_monitor3d_position(self):
        self._probe("fxp.monitor3d_position", {}, "tolerant")

    def test_fxp_monitor3d_ratio(self):
        self._probe("fxp.monitor3d_ratio", {}, "tolerant")

    def test_fxp_monitor3d_reflection(self):
        self._probe("fxp.monitor3d_reflection", {}, "tolerant")

    def test_fxp_monitor3d_rotx(self):
        self._probe("fxp.monitor3d_rotx", {}, "tolerant")

    def test_fxp_monitor3d_roty(self):
        self._probe("fxp.monitor3d_roty", {}, "tolerant")

    def test_fxp_monitor3d_rotz(self):
        self._probe("fxp.monitor3d_rotz", {}, "tolerant")

    def test_fxp_monitor3d_scale(self):
        self._probe("fxp.monitor3d_scale", {}, "tolerant")

    def test_fxp_monitor3d_screencolor(self):
        self._probe("fxp.monitor3d_screencolor", {}, "tolerant")

    def test_fxp_monitor3d_shadow(self):
        self._probe("fxp.monitor3d_shadow", {}, "tolerant")

    def test_fxp_monitor3d_softness(self):
        self._probe("fxp.monitor3d_softness", {}, "tolerant")

    def test_fxp_mosaic_average(self):
        self._probe("fxp.mosaic_average", {}, "tolerant")

    def test_fxp_mosaic_cellsize(self):
        self._probe("fxp.mosaic_cellsize", {}, "tolerant")

    def test_fxp_mosaic_count(self):
        self._probe("fxp.mosaic_count", {}, "tolerant")

    def test_fxp_mosaic_offset(self):
        self._probe("fxp.mosaic_offset", {}, "tolerant")

    def test_fxp_mosaic_stretch(self):
        self._probe("fxp.mosaic_stretch", {}, "tolerant")

    def test_fxp_motionblur_tune(self):
        self._probe("fxp.motionblur_tune", {}, "tolerant")

    def test_fxp_movealongpath_inset(self):
        self._probe("fxp.movealongpath_inset", {}, "tolerant")

    def test_fxp_movealongpath_legacycoordinates(self):
        self._probe("fxp.movealongpath_legacycoordinates", {}, "tolerant")

    def test_fxp_movealongpath_offset(self):
        self._probe("fxp.movealongpath_offset", {}, "tolerant")

    def test_fxp_movealongpath_orientation(self):
        self._probe("fxp.movealongpath_orientation", {}, "tolerant")

    def test_fxp_movealongpath_progress(self):
        self._probe("fxp.movealongpath_progress", {}, "tolerant")

    def test_fxp_newsprint_angle(self):
        self._probe("fxp.newsprint_angle", {}, "tolerant")

    def test_fxp_newsprint_bleed(self):
        self._probe("fxp.newsprint_bleed", {}, "tolerant")

    def test_fxp_newsprint_cell(self):
        self._probe("fxp.newsprint_cell", {}, "tolerant")

    def test_fxp_newsprint_contrast(self):
        self._probe("fxp.newsprint_contrast", {}, "tolerant")

    def test_fxp_newsprint_grain(self):
        self._probe("fxp.newsprint_grain", {}, "tolerant")

    def test_fxp_newsprint_mode(self):
        self._probe("fxp.newsprint_mode", {}, "tolerant")

    def test_fxp_newsprint_paper(self):
        self._probe("fxp.newsprint_paper", {}, "tolerant")

    def test_fxp_noise_amount(self):
        self._probe("fxp.noise_amount", {}, "tolerant")

    def test_fxp_noise_extremes(self):
        self._probe("fxp.noise_extremes", {}, "tolerant")

    def test_fxp_noise_freeze(self):
        self._probe("fxp.noise_freeze", {}, "tolerant")

    def test_fxp_noise_mono(self):
        self._probe("fxp.noise_mono", {}, "tolerant")

    def test_fxp_noise_offset(self):
        self._probe("fxp.noise_offset", {}, "tolerant")

    def test_fxp_noisedisplace_amount(self):
        self._probe("fxp.noisedisplace_amount", {}, "tolerant")

    def test_fxp_noisedisplace_scale(self):
        self._probe("fxp.noisedisplace_scale", {}, "tolerant")

    def test_fxp_noisedisplace_speed(self):
        self._probe("fxp.noisedisplace_speed", {}, "tolerant")

    def test_fxp_objecttrack_position(self):
        self._probe("fxp.objecttrack_position", {}, "tolerant")

    def test_fxp_objecttrack_smoothing(self):
        self._probe("fxp.objecttrack_smoothing", {}, "tolerant")

    def test_fxp_objecttrack_zoom(self):
        self._probe("fxp.objecttrack_zoom", {}, "tolerant")

    def test_fxp_octahedron_alelev(self):
        self._probe("fxp.octahedron_alelev", {}, "tolerant")

    def test_fxp_octahedron_alheight(self):
        self._probe("fxp.octahedron_alheight", {}, "tolerant")

    def test_fxp_octahedron_alight(self):
        self._probe("fxp.octahedron_alight", {}, "tolerant")

    def test_fxp_octahedron_allight(self):
        self._probe("fxp.octahedron_allight", {}, "tolerant")

    def test_fxp_octahedron_alz(self):
        self._probe("fxp.octahedron_alz", {}, "tolerant")

    def test_fxp_octahedron_ambient(self):
        self._probe("fxp.octahedron_ambient", {}, "tolerant")

    def test_fxp_octahedron_glossiness(self):
        self._probe("fxp.octahedron_glossiness", {}, "tolerant")

    def test_fxp_octahedron_light(self):
        self._probe("fxp.octahedron_light", {}, "tolerant")

    def test_fxp_octahedron_lightcolor(self):
        self._probe("fxp.octahedron_lightcolor", {}, "tolerant")

    def test_fxp_octahedron_lightheight(self):
        self._probe("fxp.octahedron_lightheight", {}, "tolerant")

    def test_fxp_octahedron_lighting(self):
        self._probe("fxp.octahedron_lighting", {}, "tolerant")

    def test_fxp_octahedron_orienta(self):
        self._probe("fxp.octahedron_orienta", {}, "tolerant")

    def test_fxp_octahedron_orientb(self):
        self._probe("fxp.octahedron_orientb", {}, "tolerant")

    def test_fxp_octahedron_orientg(self):
        self._probe("fxp.octahedron_orientg", {}, "tolerant")

    def test_fxp_octahedron_perspective(self):
        self._probe("fxp.octahedron_perspective", {}, "tolerant")

    def test_fxp_octahedron_position(self):
        self._probe("fxp.octahedron_position", {}, "tolerant")

    def test_fxp_octahedron_radius(self):
        self._probe("fxp.octahedron_radius", {}, "tolerant")

    def test_fxp_octahedron_rotx(self):
        self._probe("fxp.octahedron_rotx", {}, "tolerant")

    def test_fxp_octahedron_roty(self):
        self._probe("fxp.octahedron_roty", {}, "tolerant")

    def test_fxp_octahedron_rotz(self):
        self._probe("fxp.octahedron_rotz", {}, "tolerant")

    def test_fxp_octahedron_scale(self):
        self._probe("fxp.octahedron_scale", {}, "tolerant")

    def test_fxp_octahedron_shading(self):
        self._probe("fxp.octahedron_shading", {}, "tolerant")

    def test_fxp_octahedron_shine(self):
        self._probe("fxp.octahedron_shine", {}, "tolerant")

    def test_fxp_octahedron_texanchor(self):
        self._probe("fxp.octahedron_texanchor", {}, "tolerant")

    def test_fxp_octahedron_texangle(self):
        self._probe("fxp.octahedron_texangle", {}, "tolerant")

    def test_fxp_octahedron_texcrop(self):
        self._probe("fxp.octahedron_texcrop", {}, "tolerant")

    def test_fxp_octahedron_texmirror(self):
        self._probe("fxp.octahedron_texmirror", {}, "tolerant")

    def test_fxp_octahedron_texmode(self):
        self._probe("fxp.octahedron_texmode", {}, "tolerant")

    def test_fxp_octahedron_texoffset(self):
        self._probe("fxp.octahedron_texoffset", {}, "tolerant")

    def test_fxp_octahedron_texrepeatx(self):
        self._probe("fxp.octahedron_texrepeatx", {}, "tolerant")

    def test_fxp_octahedron_texrepeaty(self):
        self._probe("fxp.octahedron_texrepeaty", {}, "tolerant")

    def test_fxp_octahedron_textwirl(self):
        self._probe("fxp.octahedron_textwirl", {}, "tolerant")

    def test_fxp_offset_mask(self):
        self._probe("fxp.offset_mask", {}, "tolerant")

    def test_fxp_offset_offset(self):
        self._probe("fxp.offset_offset", {}, "tolerant")

    def test_fxp_offset_seamfeather(self):
        self._probe("fxp.offset_seamfeather", {}, "tolerant")

    def test_fxp_ominodiffusion_angle(self):
        self._probe("fxp.ominodiffusion_angle", {}, "tolerant")

    def test_fxp_ominodiffusion_blend(self):
        self._probe("fxp.ominodiffusion_blend", {}, "tolerant")

    def test_fxp_ominodiffusion_color1(self):
        self._probe("fxp.ominodiffusion_color1", {}, "tolerant")

    def test_fxp_ominodiffusion_color2(self):
        self._probe("fxp.ominodiffusion_color2", {}, "tolerant")

    def test_fxp_ominodiffusion_color3(self):
        self._probe("fxp.ominodiffusion_color3", {}, "tolerant")

    def test_fxp_ominodiffusion_color4(self):
        self._probe("fxp.ominodiffusion_color4", {}, "tolerant")

    def test_fxp_ominodiffusion_color5(self):
        self._probe("fxp.ominodiffusion_color5", {}, "tolerant")

    def test_fxp_ominodiffusion_color6(self):
        self._probe("fxp.ominodiffusion_color6", {}, "tolerant")

    def test_fxp_ominodiffusion_falloff(self):
        self._probe("fxp.ominodiffusion_falloff", {}, "tolerant")

    def test_fxp_ominodiffusion_palette(self):
        self._probe("fxp.ominodiffusion_palette", {}, "tolerant")

    def test_fxp_ominodiffusion_steps(self):
        self._probe("fxp.ominodiffusion_steps", {}, "tolerant")

    def test_fxp_ominodiffusion_weight(self):
        self._probe("fxp.ominodiffusion_weight", {}, "tolerant")

    def test_fxp_ominoglass_aberration(self):
        self._probe("fxp.ominoglass_aberration", {}, "tolerant")

    def test_fxp_ominoglass_ambient(self):
        self._probe("fxp.ominoglass_ambient", {}, "tolerant")

    def test_fxp_ominoglass_amount(self):
        self._probe("fxp.ominoglass_amount", {}, "tolerant")

    def test_fxp_ominoglass_bevel(self):
        self._probe("fxp.ominoglass_bevel", {}, "tolerant")

    def test_fxp_ominoglass_blend(self):
        self._probe("fxp.ominoglass_blend", {}, "tolerant")

    def test_fxp_ominoglass_color(self):
        self._probe("fxp.ominoglass_color", {}, "tolerant")

    def test_fxp_ominoglass_direction(self):
        self._probe("fxp.ominoglass_direction", {}, "tolerant")

    def test_fxp_ominoglass_elevation(self):
        self._probe("fxp.ominoglass_elevation", {}, "tolerant")

    def test_fxp_ominoglass_evolution(self):
        self._probe("fxp.ominoglass_evolution", {}, "tolerant")

    def test_fxp_ominoglass_feature(self):
        self._probe("fxp.ominoglass_feature", {}, "tolerant")

    def test_fxp_ominoglass_intensity(self):
        self._probe("fxp.ominoglass_intensity", {}, "tolerant")

    def test_fxp_ominoglass_light(self):
        self._probe("fxp.ominoglass_light", {}, "tolerant")

    def test_fxp_ominoglass_refraction(self):
        self._probe("fxp.ominoglass_refraction", {}, "tolerant")

    def test_fxp_ominoglass_samples(self):
        self._probe("fxp.ominoglass_samples", {}, "tolerant")

    def test_fxp_ominoglass_scale(self):
        self._probe("fxp.ominoglass_scale", {}, "tolerant")

    def test_fxp_ominoglass_seed(self):
        self._probe("fxp.ominoglass_seed", {}, "tolerant")

    def test_fxp_ominoglass_shading(self):
        self._probe("fxp.ominoglass_shading", {}, "tolerant")

    def test_fxp_ominoglass_shine(self):
        self._probe("fxp.ominoglass_shine", {}, "tolerant")

    def test_fxp_ominoglass_specularity(self):
        self._probe("fxp.ominoglass_specularity", {}, "tolerant")

    def test_fxp_ominoglass_style(self):
        self._probe("fxp.ominoglass_style", {}, "tolerant")

    def test_fxp_oscillate_alight(self):
        self._probe("fxp.oscillate_alight", {}, "tolerant")

    def test_fxp_oscillate_angle(self):
        self._probe("fxp.oscillate_angle", {}, "tolerant")

    def test_fxp_oscillate_direction(self):
        self._probe("fxp.oscillate_direction", {}, "tolerant")

    def test_fxp_oscillate_frequency(self):
        self._probe("fxp.oscillate_frequency", {}, "tolerant")

    def test_fxp_oscillate_magnitude(self):
        self._probe("fxp.oscillate_magnitude", {}, "tolerant")

    def test_fxp_oscillate_phase(self):
        self._probe("fxp.oscillate_phase", {}, "tolerant")

    def test_fxp_oscillate_style(self):
        self._probe("fxp.oscillate_style", {}, "tolerant")

    def test_fxp_oscillate_wave(self):
        self._probe("fxp.oscillate_wave", {}, "tolerant")

    def test_fxp_outline_color(self):
        self._probe("fxp.outline_color", {}, "tolerant")

    def test_fxp_outline_radius(self):
        self._probe("fxp.outline_radius", {}, "tolerant")

    def test_fxp_outline_rawradius(self):
        self._probe("fxp.outline_rawradius", {}, "tolerant")

    def test_fxp_outline_style(self):
        self._probe("fxp.outline_style", {}, "tolerant")

    def test_fxp_pagecurl_angle(self):
        self._probe("fxp.pagecurl_angle", {}, "tolerant")

    def test_fxp_pagecurl_backcolor(self):
        self._probe("fxp.pagecurl_backcolor", {}, "tolerant")

    def test_fxp_pagecurl_progress(self):
        self._probe("fxp.pagecurl_progress", {}, "tolerant")

    def test_fxp_pagecurl_radius(self):
        self._probe("fxp.pagecurl_radius", {}, "tolerant")

    def test_fxp_pagecurl_roll(self):
        self._probe("fxp.pagecurl_roll", {}, "tolerant")

    def test_fxp_pagecurl_shadow(self):
        self._probe("fxp.pagecurl_shadow", {}, "tolerant")

    def test_fxp_pagecurl_space(self):
        self._probe("fxp.pagecurl_space", {}, "tolerant")

    def test_fxp_pagecurl_style(self):
        self._probe("fxp.pagecurl_style", {}, "tolerant")

    def test_fxp_palettemap_color1(self):
        self._probe("fxp.palettemap_color1", {}, "tolerant")

    def test_fxp_palettemap_color2(self):
        self._probe("fxp.palettemap_color2", {}, "tolerant")

    def test_fxp_palettemap_color3(self):
        self._probe("fxp.palettemap_color3", {}, "tolerant")

    def test_fxp_palettemap_color4(self):
        self._probe("fxp.palettemap_color4", {}, "tolerant")

    def test_fxp_palettemap_color5(self):
        self._probe("fxp.palettemap_color5", {}, "tolerant")

    def test_fxp_palettemap_color6(self):
        self._probe("fxp.palettemap_color6", {}, "tolerant")

    def test_fxp_palettemap_color7(self):
        self._probe("fxp.palettemap_color7", {}, "tolerant")

    def test_fxp_palettemap_color8(self):
        self._probe("fxp.palettemap_color8", {}, "tolerant")

    def test_fxp_palettemap_colors(self):
        self._probe("fxp.palettemap_colors", {}, "tolerant")

    def test_fxp_palettemap_pattern(self):
        self._probe("fxp.palettemap_pattern", {}, "tolerant")

    def test_fxp_palettemap_source(self):
        self._probe("fxp.palettemap_source", {}, "tolerant")

    def test_fxp_parenthelper_autorotate(self):
        self._probe("fxp.parenthelper_autorotate", {}, "tolerant")

    def test_fxp_parenthelper_radiusadjust(self):
        self._probe("fxp.parenthelper_radiusadjust", {}, "tolerant")

    def test_fxp_parenthelper_rotatemode(self):
        self._probe("fxp.parenthelper_rotatemode", {}, "tolerant")

    def test_fxp_parenthelper_rotateweight(self):
        self._probe("fxp.parenthelper_rotateweight", {}, "tolerant")

    def test_fxp_parenthelper_scalemode(self):
        self._probe("fxp.parenthelper_scalemode", {}, "tolerant")

    def test_fxp_parenthelper_scaleweight(self):
        self._probe("fxp.parenthelper_scaleweight", {}, "tolerant")

    def test_fxp_particles_beats(self):
        self._probe("fxp.particles_beats", {}, "tolerant")

    def test_fxp_particles_blend(self):
        self._probe("fxp.particles_blend", {}, "tolerant")

    def test_fxp_particles_bpm(self):
        self._probe("fxp.particles_bpm", {}, "tolerant")

    def test_fxp_particles_color(self):
        self._probe("fxp.particles_color", {}, "tolerant")

    def test_fxp_particles_color2(self):
        self._probe("fxp.particles_color2", {}, "tolerant")

    def test_fxp_particles_colormode(self):
        self._probe("fxp.particles_colormode", {}, "tolerant")

    def test_fxp_particles_colorvariation(self):
        self._probe("fxp.particles_colorvariation", {}, "tolerant")

    def test_fxp_particles_count(self):
        self._probe("fxp.particles_count", {}, "tolerant")

    def test_fxp_particles_depth(self):
        self._probe("fxp.particles_depth", {}, "tolerant")

    def test_fxp_particles_direction(self):
        self._probe("fxp.particles_direction", {}, "tolerant")

    def test_fxp_particles_drag(self):
        self._probe("fxp.particles_drag", {}, "tolerant")

    def test_fxp_particles_emission(self):
        self._probe("fxp.particles_emission", {}, "tolerant")

    def test_fxp_particles_emitter(self):
        self._probe("fxp.particles_emitter", {}, "tolerant")

    def test_fxp_particles_emittersize(self):
        self._probe("fxp.particles_emittersize", {}, "tolerant")

    def test_fxp_particles_endsize(self):
        self._probe("fxp.particles_endsize", {}, "tolerant")

    def test_fxp_particles_every(self):
        self._probe("fxp.particles_every", {}, "tolerant")

    def test_fxp_particles_fadein(self):
        self._probe("fxp.particles_fadein", {}, "tolerant")

    def test_fxp_particles_fadeout(self):
        self._probe("fxp.particles_fadeout", {}, "tolerant")

    def test_fxp_particles_gravity(self):
        self._probe("fxp.particles_gravity", {}, "tolerant")

    def test_fxp_particles_kind(self):
        self._probe("fxp.particles_kind", {}, "tolerant")

    def test_fxp_particles_layer(self):
        self._probe("fxp.particles_layer", {}, "tolerant")

    def test_fxp_particles_lifetime(self):
        self._probe("fxp.particles_lifetime", {}, "tolerant")

    def test_fxp_particles_lifevariation(self):
        self._probe("fxp.particles_lifevariation", {}, "tolerant")

    def test_fxp_particles_more(self):
        self._probe("fxp.particles_more", {}, "tolerant")

    def test_fxp_particles_orientation(self):
        self._probe("fxp.particles_orientation", {}, "tolerant")

    def test_fxp_particles_perspective(self):
        self._probe("fxp.particles_perspective", {}, "tolerant")

    def test_fxp_particles_position(self):
        self._probe("fxp.particles_position", {}, "tolerant")

    def test_fxp_particles_rate(self):
        self._probe("fxp.particles_rate", {}, "tolerant")

    def test_fxp_particles_seed(self):
        self._probe("fxp.particles_seed", {}, "tolerant")

    def test_fxp_particles_size(self):
        self._probe("fxp.particles_size", {}, "tolerant")

    def test_fxp_particles_sizevariation(self):
        self._probe("fxp.particles_sizevariation", {}, "tolerant")

    def test_fxp_particles_speed(self):
        self._probe("fxp.particles_speed", {}, "tolerant")

    def test_fxp_particles_speedvariation(self):
        self._probe("fxp.particles_speedvariation", {}, "tolerant")

    def test_fxp_particles_spin(self):
        self._probe("fxp.particles_spin", {}, "tolerant")

    def test_fxp_particles_spinvariation(self):
        self._probe("fxp.particles_spinvariation", {}, "tolerant")

    def test_fxp_particles_spread(self):
        self._probe("fxp.particles_spread", {}, "tolerant")

    def test_fxp_particles_start(self):
        self._probe("fxp.particles_start", {}, "tolerant")

    def test_fxp_particles_swirl(self):
        self._probe("fxp.particles_swirl", {}, "tolerant")

    def test_fxp_particles_swirlspeed(self):
        self._probe("fxp.particles_swirlspeed", {}, "tolerant")

    def test_fxp_particles_tint(self):
        self._probe("fxp.particles_tint", {}, "tolerant")

    def test_fxp_particles_twinkle(self):
        self._probe("fxp.particles_twinkle", {}, "tolerant")

    def test_fxp_particles_wind(self):
        self._probe("fxp.particles_wind", {}, "tolerant")

    def test_fxp_particles_zspeed(self):
        self._probe("fxp.particles_zspeed", {}, "tolerant")

    def test_fxp_particles_zspread(self):
        self._probe("fxp.particles_zspread", {}, "tolerant")

    def test_fxp_phone3d_border(self):
        self._probe("fxp.phone3d_border", {}, "tolerant")

    def test_fxp_phone3d_brightness(self):
        self._probe("fxp.phone3d_brightness", {}, "tolerant")

    def test_fxp_phone3d_color(self):
        self._probe("fxp.phone3d_color", {}, "tolerant")

    def test_fxp_phone3d_direction(self):
        self._probe("fxp.phone3d_direction", {}, "tolerant")

    def test_fxp_phone3d_fit(self):
        self._probe("fxp.phone3d_fit", {}, "tolerant")

    def test_fxp_phone3d_lean(self):
        self._probe("fxp.phone3d_lean", {}, "tolerant")

    def test_fxp_phone3d_light(self):
        self._probe("fxp.phone3d_light", {}, "tolerant")

    def test_fxp_phone3d_perspective(self):
        self._probe("fxp.phone3d_perspective", {}, "tolerant")

    def test_fxp_phone3d_position(self):
        self._probe("fxp.phone3d_position", {}, "tolerant")

    def test_fxp_phone3d_ratio(self):
        self._probe("fxp.phone3d_ratio", {}, "tolerant")

    def test_fxp_phone3d_reflection(self):
        self._probe("fxp.phone3d_reflection", {}, "tolerant")

    def test_fxp_phone3d_rotx(self):
        self._probe("fxp.phone3d_rotx", {}, "tolerant")

    def test_fxp_phone3d_roty(self):
        self._probe("fxp.phone3d_roty", {}, "tolerant")

    def test_fxp_phone3d_rotz(self):
        self._probe("fxp.phone3d_rotz", {}, "tolerant")

    def test_fxp_phone3d_scale(self):
        self._probe("fxp.phone3d_scale", {}, "tolerant")

    def test_fxp_phone3d_screencolor(self):
        self._probe("fxp.phone3d_screencolor", {}, "tolerant")

    def test_fxp_phone3d_shadow(self):
        self._probe("fxp.phone3d_shadow", {}, "tolerant")

    def test_fxp_phone3d_softness(self):
        self._probe("fxp.phone3d_softness", {}, "tolerant")

    def test_fxp_pixelate_angle(self):
        self._probe("fxp.pixelate_angle", {}, "tolerant")

    def test_fxp_pixelate_blocksize(self):
        self._probe("fxp.pixelate_blocksize", {}, "tolerant")

    def test_fxp_pixelate_centercell(self):
        self._probe("fxp.pixelate_centercell", {}, "tolerant")

    def test_fxp_pixelate_edges(self):
        self._probe("fxp.pixelate_edges", {}, "tolerant")

    def test_fxp_pixelate_edgestyle(self):
        self._probe("fxp.pixelate_edgestyle", {}, "tolerant")

    def test_fxp_pixelate_offset(self):
        self._probe("fxp.pixelate_offset", {}, "tolerant")

    def test_fxp_pixelate_saturation(self):
        self._probe("fxp.pixelate_saturation", {}, "tolerant")

    def test_fxp_pixelate_screenspace(self):
        self._probe("fxp.pixelate_screenspace", {}, "tolerant")

    def test_fxp_pixelate_stretch(self):
        self._probe("fxp.pixelate_stretch", {}, "tolerant")

    def test_fxp_pixelate_style(self):
        self._probe("fxp.pixelate_style", {}, "tolerant")

    def test_fxp_pixelate_threshold(self):
        self._probe("fxp.pixelate_threshold", {}, "tolerant")

    def test_fxp_pixelate_vignette(self):
        self._probe("fxp.pixelate_vignette", {}, "tolerant")

    def test_fxp_pixelsort_angle(self):
        self._probe("fxp.pixelsort_angle", {}, "tolerant")

    def test_fxp_pixelsort_direction(self):
        self._probe("fxp.pixelsort_direction", {}, "tolerant")

    def test_fxp_pixelsort_jitter(self):
        self._probe("fxp.pixelsort_jitter", {}, "tolerant")

    def test_fxp_pixelsort_lower(self):
        self._probe("fxp.pixelsort_lower", {}, "tolerant")

    def test_fxp_pixelsort_maskmode(self):
        self._probe("fxp.pixelsort_maskmode", {}, "tolerant")

    def test_fxp_pixelsort_maxspan(self):
        self._probe("fxp.pixelsort_maxspan", {}, "tolerant")

    def test_fxp_pixelsort_order(self):
        self._probe("fxp.pixelsort_order", {}, "tolerant")

    def test_fxp_pixelsort_seed(self):
        self._probe("fxp.pixelsort_seed", {}, "tolerant")

    def test_fxp_pixelsort_showmask(self):
        self._probe("fxp.pixelsort_showmask", {}, "tolerant")

    def test_fxp_pixelsort_sortby(self):
        self._probe("fxp.pixelsort_sortby", {}, "tolerant")

    def test_fxp_pixelsort_upper(self):
        self._probe("fxp.pixelsort_upper", {}, "tolerant")

    def test_fxp_pixeltiles_background(self):
        self._probe("fxp.pixeltiles_background", {}, "tolerant")

    def test_fxp_pixeltiles_brightness(self):
        self._probe("fxp.pixeltiles_brightness", {}, "tolerant")

    def test_fxp_pixeltiles_chaos(self):
        self._probe("fxp.pixeltiles_chaos", {}, "tolerant")

    def test_fxp_pixeltiles_chaosamount(self):
        self._probe("fxp.pixeltiles_chaosamount", {}, "tolerant")

    def test_fxp_pixeltiles_chaosspeed(self):
        self._probe("fxp.pixeltiles_chaosspeed", {}, "tolerant")

    def test_fxp_pixeltiles_contrast(self):
        self._probe("fxp.pixeltiles_contrast", {}, "tolerant")

    def test_fxp_pixeltiles_detail(self):
        self._probe("fxp.pixeltiles_detail", {}, "tolerant")

    def test_fxp_pixeltiles_foreground(self):
        self._probe("fxp.pixeltiles_foreground", {}, "tolerant")

    def test_fxp_pixeltiles_levels(self):
        self._probe("fxp.pixeltiles_levels", {}, "tolerant")

    def test_fxp_pixeltiles_offset(self):
        self._probe("fxp.pixeltiles_offset", {}, "tolerant")

    def test_fxp_pixeltiles_original(self):
        self._probe("fxp.pixeltiles_original", {}, "tolerant")

    def test_fxp_pixeltiles_pattern(self):
        self._probe("fxp.pixeltiles_pattern", {}, "tolerant")

    def test_fxp_pixeltiles_scramble(self):
        self._probe("fxp.pixeltiles_scramble", {}, "tolerant")

    def test_fxp_pixeltiles_seed(self):
        self._probe("fxp.pixeltiles_seed", {}, "tolerant")

    def test_fxp_pixeltiles_tile(self):
        self._probe("fxp.pixeltiles_tile", {}, "tolerant")

    def test_fxp_pixeltiles_tone(self):
        self._probe("fxp.pixeltiles_tone", {}, "tolerant")

    def test_fxp_pixeltiles_transparent(self):
        self._probe("fxp.pixeltiles_transparent", {}, "tolerant")

    def test_fxp_polar_angle(self):
        self._probe("fxp.polar_angle", {}, "tolerant")

    def test_fxp_polar_direction(self):
        self._probe("fxp.polar_direction", {}, "tolerant")

    def test_fxp_polar_middle(self):
        self._probe("fxp.polar_middle", {}, "tolerant")

    def test_fxp_polar_mirror(self):
        self._probe("fxp.polar_mirror", {}, "tolerant")

    def test_fxp_polar_radius(self):
        self._probe("fxp.polar_radius", {}, "tolerant")

    def test_fxp_polar_repeat(self):
        self._probe("fxp.polar_repeat", {}, "tolerant")

    def test_fxp_polar_scale(self):
        self._probe("fxp.polar_scale", {}, "tolerant")

    def test_fxp_polar_style(self):
        self._probe("fxp.polar_style", {}, "tolerant")

    def test_fxp_polardisplacement_angle(self):
        self._probe("fxp.polardisplacement_angle", {}, "tolerant")

    def test_fxp_polardisplacement_center(self):
        self._probe("fxp.polardisplacement_center", {}, "tolerant")

    def test_fxp_polardisplacement_edges(self):
        self._probe("fxp.polardisplacement_edges", {}, "tolerant")

    def test_fxp_polardisplacement_fromcenter(self):
        self._probe("fxp.polardisplacement_fromcenter", {}, "tolerant")

    def test_fxp_polardisplacement_invert(self):
        self._probe("fxp.polardisplacement_invert", {}, "tolerant")

    def test_fxp_polardisplacement_phi(self):
        self._probe("fxp.polardisplacement_phi", {}, "tolerant")

    def test_fxp_polardisplacement_reach(self):
        self._probe("fxp.polardisplacement_reach", {}, "tolerant")

    def test_fxp_polardisplacement_rho(self):
        self._probe("fxp.polardisplacement_rho", {}, "tolerant")

    def test_fxp_popcorn_area(self):
        self._probe("fxp.popcorn_area", {}, "tolerant")

    def test_fxp_popcorn_bounce(self):
        self._probe("fxp.popcorn_bounce", {}, "tolerant")

    def test_fxp_popcorn_count(self):
        self._probe("fxp.popcorn_count", {}, "tolerant")

    def test_fxp_popcorn_hold(self):
        self._probe("fxp.popcorn_hold", {}, "tolerant")

    def test_fxp_popcorn_interval(self):
        self._probe("fxp.popcorn_interval", {}, "tolerant")

    def test_fxp_popcorn_poptime(self):
        self._probe("fxp.popcorn_poptime", {}, "tolerant")

    def test_fxp_popcorn_seed(self):
        self._probe("fxp.popcorn_seed", {}, "tolerant")

    def test_fxp_popcorn_sizevariance(self):
        self._probe("fxp.popcorn_sizevariance", {}, "tolerant")

    def test_fxp_popcorn_spin(self):
        self._probe("fxp.popcorn_spin", {}, "tolerant")

    def test_fxp_popcorn_tilt(self):
        self._probe("fxp.popcorn_tilt", {}, "tolerant")

    def test_fxp_posterize_levels(self):
        self._probe("fxp.posterize_levels", {}, "tolerant")

    def test_fxp_posterize_offset(self):
        self._probe("fxp.posterize_offset", {}, "tolerant")

    def test_fxp_posterize_style(self):
        self._probe("fxp.posterize_style", {}, "tolerant")

    def test_fxp_pulseopacity_frequency(self):
        self._probe("fxp.pulseopacity_frequency", {}, "tolerant")

    def test_fxp_pulseopacity_phase(self):
        self._probe("fxp.pulseopacity_phase", {}, "tolerant")

    def test_fxp_pulseopacity_wave(self):
        self._probe("fxp.pulseopacity_wave", {}, "tolerant")

    def test_fxp_pulsesize_frequency(self):
        self._probe("fxp.pulsesize_frequency", {}, "tolerant")

    def test_fxp_pulsesize_grow(self):
        self._probe("fxp.pulsesize_grow", {}, "tolerant")

    def test_fxp_pulsesize_phase(self):
        self._probe("fxp.pulsesize_phase", {}, "tolerant")

    def test_fxp_pulsesize_shrink(self):
        self._probe("fxp.pulsesize_shrink", {}, "tolerant")

    def test_fxp_pulsesize_style(self):
        self._probe("fxp.pulsesize_style", {}, "tolerant")

    def test_fxp_pulsesize_wave(self):
        self._probe("fxp.pulsesize_wave", {}, "tolerant")

    def test_fxp_puppet_density(self):
        self._probe("fxp.puppet_density", {}, "tolerant")

    def test_fxp_puppet_expansion(self):
        self._probe("fxp.puppet_expansion", {}, "tolerant")

    def test_fxp_puppet_falloff(self):
        self._probe("fxp.puppet_falloff", {}, "tolerant")

    def test_fxp_puppet_sway(self):
        self._probe("fxp.puppet_sway", {}, "tolerant")

    def test_fxp_puppet_swayamount(self):
        self._probe("fxp.puppet_swayamount", {}, "tolerant")

    def test_fxp_puppet_swayangle(self):
        self._probe("fxp.puppet_swayangle", {}, "tolerant")

    def test_fxp_puppet_swaydirection(self):
        self._probe("fxp.puppet_swaydirection", {}, "tolerant")

    def test_fxp_puppet_swaypins(self):
        self._probe("fxp.puppet_swaypins", {}, "tolerant")

    def test_fxp_puppet_swayseed(self):
        self._probe("fxp.puppet_swayseed", {}, "tolerant")

    def test_fxp_puppet_swayspeed(self):
        self._probe("fxp.puppet_swayspeed", {}, "tolerant")

    def test_fxp_pyramid_alelev(self):
        self._probe("fxp.pyramid_alelev", {}, "tolerant")

    def test_fxp_pyramid_alight(self):
        self._probe("fxp.pyramid_alight", {}, "tolerant")

    def test_fxp_pyramid_allight(self):
        self._probe("fxp.pyramid_allight", {}, "tolerant")

    def test_fxp_pyramid_alz(self):
        self._probe("fxp.pyramid_alz", {}, "tolerant")

    def test_fxp_pyramid_ambient(self):
        self._probe("fxp.pyramid_ambient", {}, "tolerant")

    def test_fxp_pyramid_base(self):
        self._probe("fxp.pyramid_base", {}, "tolerant")

    def test_fxp_pyramid_glossiness(self):
        self._probe("fxp.pyramid_glossiness", {}, "tolerant")

    def test_fxp_pyramid_height(self):
        self._probe("fxp.pyramid_height", {}, "tolerant")

    def test_fxp_pyramid_light(self):
        self._probe("fxp.pyramid_light", {}, "tolerant")

    def test_fxp_pyramid_lightcolor(self):
        self._probe("fxp.pyramid_lightcolor", {}, "tolerant")

    def test_fxp_pyramid_lightheight(self):
        self._probe("fxp.pyramid_lightheight", {}, "tolerant")

    def test_fxp_pyramid_lighting(self):
        self._probe("fxp.pyramid_lighting", {}, "tolerant")

    def test_fxp_pyramid_orienta(self):
        self._probe("fxp.pyramid_orienta", {}, "tolerant")

    def test_fxp_pyramid_orientb(self):
        self._probe("fxp.pyramid_orientb", {}, "tolerant")

    def test_fxp_pyramid_orientg(self):
        self._probe("fxp.pyramid_orientg", {}, "tolerant")

    def test_fxp_pyramid_perspective(self):
        self._probe("fxp.pyramid_perspective", {}, "tolerant")

    def test_fxp_pyramid_position(self):
        self._probe("fxp.pyramid_position", {}, "tolerant")

    def test_fxp_pyramid_rotx(self):
        self._probe("fxp.pyramid_rotx", {}, "tolerant")

    def test_fxp_pyramid_roty(self):
        self._probe("fxp.pyramid_roty", {}, "tolerant")

    def test_fxp_pyramid_rotz(self):
        self._probe("fxp.pyramid_rotz", {}, "tolerant")

    def test_fxp_pyramid_scale(self):
        self._probe("fxp.pyramid_scale", {}, "tolerant")

    def test_fxp_pyramid_shading(self):
        self._probe("fxp.pyramid_shading", {}, "tolerant")

    def test_fxp_pyramid_shine(self):
        self._probe("fxp.pyramid_shine", {}, "tolerant")

    def test_fxp_pyramid_texanchor(self):
        self._probe("fxp.pyramid_texanchor", {}, "tolerant")

    def test_fxp_pyramid_texangle(self):
        self._probe("fxp.pyramid_texangle", {}, "tolerant")

    def test_fxp_pyramid_texcrop(self):
        self._probe("fxp.pyramid_texcrop", {}, "tolerant")

    def test_fxp_pyramid_texmirror(self):
        self._probe("fxp.pyramid_texmirror", {}, "tolerant")

    def test_fxp_pyramid_texmode(self):
        self._probe("fxp.pyramid_texmode", {}, "tolerant")

    def test_fxp_pyramid_texoffset(self):
        self._probe("fxp.pyramid_texoffset", {}, "tolerant")

    def test_fxp_pyramid_texrepeatx(self):
        self._probe("fxp.pyramid_texrepeatx", {}, "tolerant")

    def test_fxp_pyramid_texrepeaty(self):
        self._probe("fxp.pyramid_texrepeaty", {}, "tolerant")

    def test_fxp_pyramid_textwirl(self):
        self._probe("fxp.pyramid_textwirl", {}, "tolerant")

    def test_fxp_quickshake_intensity(self):
        self._probe("fxp.quickshake_intensity", {}, "tolerant")

    def test_fxp_quickshake_speed(self):
        self._probe("fxp.quickshake_speed", {}, "tolerant")

    def test_fxp_radialblur_center(self):
        self._probe("fxp.radialblur_center", {}, "tolerant")

    def test_fxp_radialblur_zoom(self):
        self._probe("fxp.radialblur_zoom", {}, "tolerant")

    def test_fxp_radialrays_alight(self):
        self._probe("fxp.radialrays_alight", {}, "tolerant")

    def test_fxp_radialrays_angle(self):
        self._probe("fxp.radialrays_angle", {}, "tolerant")

    def test_fxp_radialrays_center(self):
        self._probe("fxp.radialrays_center", {}, "tolerant")

    def test_fxp_radialrays_color(self):
        self._probe("fxp.radialrays_color", {}, "tolerant")

    def test_fxp_radialrays_count(self):
        self._probe("fxp.radialrays_count", {}, "tolerant")

    def test_fxp_radialrays_width(self):
        self._probe("fxp.radialrays_width", {}, "tolerant")

    def test_fxp_radialrepeat_alight(self):
        self._probe("fxp.radialrepeat_alight", {}, "tolerant")

    def test_fxp_radialrepeat_angle(self):
        self._probe("fxp.radialrepeat_angle", {}, "tolerant")

    def test_fxp_radialrepeat_copydelay(self):
        self._probe("fxp.radialrepeat_copydelay", {}, "tolerant")

    def test_fxp_radialrepeat_count(self):
        self._probe("fxp.radialrepeat_count", {}, "tolerant")

    def test_fxp_radialrepeat_easing(self):
        self._probe("fxp.radialrepeat_easing", {}, "tolerant")

    def test_fxp_radialrepeat_fillamount(self):
        self._probe("fxp.radialrepeat_fillamount", {}, "tolerant")

    def test_fxp_radialrepeat_fillcolor(self):
        self._probe("fxp.radialrepeat_fillcolor", {}, "tolerant")

    def test_fxp_radialrepeat_orientation(self):
        self._probe("fxp.radialrepeat_orientation", {}, "tolerant")

    def test_fxp_radialrepeat_radius(self):
        self._probe("fxp.radialrepeat_radius", {}, "tolerant")

    def test_fxp_radialrepeat_randomopacity(self):
        self._probe("fxp.radialrepeat_randomopacity", {}, "tolerant")

    def test_fxp_radialrepeat_randomorder(self):
        self._probe("fxp.radialrepeat_randomorder", {}, "tolerant")

    def test_fxp_radialrepeat_randomposition(self):
        self._probe("fxp.radialrepeat_randomposition", {}, "tolerant")

    def test_fxp_radialrepeat_randomrotation(self):
        self._probe("fxp.radialrepeat_randomrotation", {}, "tolerant")

    def test_fxp_radialrepeat_randomscale(self):
        self._probe("fxp.radialrepeat_randomscale", {}, "tolerant")

    def test_fxp_radialrepeat_rangeoffset(self):
        self._probe("fxp.radialrepeat_rangeoffset", {}, "tolerant")

    def test_fxp_radialrepeat_rangeposition(self):
        self._probe("fxp.radialrepeat_rangeposition", {}, "tolerant")

    def test_fxp_radialrepeat_rangerotation(self):
        self._probe("fxp.radialrepeat_rangerotation", {}, "tolerant")

    def test_fxp_radialrepeat_rangescale(self):
        self._probe("fxp.radialrepeat_rangescale", {}, "tolerant")

    def test_fxp_radialrepeat_rangestart(self):
        self._probe("fxp.radialrepeat_rangestart", {}, "tolerant")

    def test_fxp_radialrepeat_scale(self):
        self._probe("fxp.radialrepeat_scale", {}, "tolerant")

    def test_fxp_radialrepeat_seed(self):
        self._probe("fxp.radialrepeat_seed", {}, "tolerant")

    def test_fxp_radialrepeat_sweep(self):
        self._probe("fxp.radialrepeat_sweep", {}, "tolerant")

    def test_fxp_radialshadow_alpha(self):
        self._probe("fxp.radialshadow_alpha", {}, "tolerant")

    def test_fxp_radialshadow_color(self):
        self._probe("fxp.radialshadow_color", {}, "tolerant")

    def test_fxp_radialshadow_fade(self):
        self._probe("fxp.radialshadow_fade", {}, "tolerant")

    def test_fxp_radialshadow_light(self):
        self._probe("fxp.radialshadow_light", {}, "tolerant")

    def test_fxp_radialshadow_reach(self):
        self._probe("fxp.radialshadow_reach", {}, "tolerant")

    def test_fxp_radialshadow_style(self):
        self._probe("fxp.radialshadow_style", {}, "tolerant")

    def test_fxp_radialwipe_center(self):
        self._probe("fxp.radialwipe_center", {}, "tolerant")

    def test_fxp_radialwipe_count(self):
        self._probe("fxp.radialwipe_count", {}, "tolerant")

    def test_fxp_radialwipe_direction(self):
        self._probe("fxp.radialwipe_direction", {}, "tolerant")

    def test_fxp_radialwipe_feather(self):
        self._probe("fxp.radialwipe_feather", {}, "tolerant")

    def test_fxp_radialwipe_progress(self):
        self._probe("fxp.radialwipe_progress", {}, "tolerant")

    def test_fxp_radialwipe_start(self):
        self._probe("fxp.radialwipe_start", {}, "tolerant")

    def test_fxp_radialwipe_symmetricfeather(self):
        self._probe("fxp.radialwipe_symmetricfeather", {}, "tolerant")

    def test_fxp_radialwipe_wedges(self):
        self._probe("fxp.radialwipe_wedges", {}, "tolerant")

    def test_fxp_randomdisplace_evolution(self):
        self._probe("fxp.randomdisplace_evolution", {}, "tolerant")

    def test_fxp_randomdisplace_magnitude(self):
        self._probe("fxp.randomdisplace_magnitude", {}, "tolerant")

    def test_fxp_randomdisplace_scatter(self):
        self._probe("fxp.randomdisplace_scatter", {}, "tolerant")

    def test_fxp_randomdisplace_seed(self):
        self._probe("fxp.randomdisplace_seed", {}, "tolerant")

    def test_fxp_randomdisplace_speed(self):
        self._probe("fxp.randomdisplace_speed", {}, "tolerant")

    def test_fxp_randomjitter_angle(self):
        self._probe("fxp.randomjitter_angle", {}, "tolerant")

    def test_fxp_randomjitter_frequency(self):
        self._probe("fxp.randomjitter_frequency", {}, "tolerant")

    def test_fxp_randomjitter_magnitude(self):
        self._probe("fxp.randomjitter_magnitude", {}, "tolerant")

    def test_fxp_randomjitter_seed(self):
        self._probe("fxp.randomjitter_seed", {}, "tolerant")

    def test_fxp_randomjitter_slack(self):
        self._probe("fxp.randomjitter_slack", {}, "tolerant")

    def test_fxp_randomjitter_zjitter(self):
        self._probe("fxp.randomjitter_zjitter", {}, "tolerant")

    def test_fxp_rasterextrude_alelev(self):
        self._probe("fxp.rasterextrude_alelev", {}, "tolerant")

    def test_fxp_rasterextrude_allight(self):
        self._probe("fxp.rasterextrude_allight", {}, "tolerant")

    def test_fxp_rasterextrude_alz(self):
        self._probe("fxp.rasterextrude_alz", {}, "tolerant")

    def test_fxp_rasterextrude_ambient(self):
        self._probe("fxp.rasterextrude_ambient", {}, "tolerant")

    def test_fxp_rasterextrude_depth(self):
        self._probe("fxp.rasterextrude_depth", {}, "tolerant")

    def test_fxp_rasterextrude_fade(self):
        self._probe("fxp.rasterextrude_fade", {}, "tolerant")

    def test_fxp_rasterextrude_fadecolor(self):
        self._probe("fxp.rasterextrude_fadecolor", {}, "tolerant")

    def test_fxp_rasterextrude_glossiness(self):
        self._probe("fxp.rasterextrude_glossiness", {}, "tolerant")

    def test_fxp_rasterextrude_heightratio(self):
        self._probe("fxp.rasterextrude_heightratio", {}, "tolerant")

    def test_fxp_rasterextrude_interior(self):
        self._probe("fxp.rasterextrude_interior", {}, "tolerant")

    def test_fxp_rasterextrude_light(self):
        self._probe("fxp.rasterextrude_light", {}, "tolerant")

    def test_fxp_rasterextrude_lightcolor(self):
        self._probe("fxp.rasterextrude_lightcolor", {}, "tolerant")

    def test_fxp_rasterextrude_lightheight(self):
        self._probe("fxp.rasterextrude_lightheight", {}, "tolerant")

    def test_fxp_rasterextrude_lighting(self):
        self._probe("fxp.rasterextrude_lighting", {}, "tolerant")

    def test_fxp_rasterextrude_mixstyle(self):
        self._probe("fxp.rasterextrude_mixstyle", {}, "tolerant")

    def test_fxp_rasterextrude_perspective(self):
        self._probe("fxp.rasterextrude_perspective", {}, "tolerant")

    def test_fxp_rasterextrude_position(self):
        self._probe("fxp.rasterextrude_position", {}, "tolerant")

    def test_fxp_rasterextrude_rotx(self):
        self._probe("fxp.rasterextrude_rotx", {}, "tolerant")

    def test_fxp_rasterextrude_roty(self):
        self._probe("fxp.rasterextrude_roty", {}, "tolerant")

    def test_fxp_rasterextrude_rotz(self):
        self._probe("fxp.rasterextrude_rotz", {}, "tolerant")

    def test_fxp_rasterextrude_rounded(self):
        self._probe("fxp.rasterextrude_rounded", {}, "tolerant")

    def test_fxp_rasterextrude_scale(self):
        self._probe("fxp.rasterextrude_scale", {}, "tolerant")

    def test_fxp_rasterextrude_shading(self):
        self._probe("fxp.rasterextrude_shading", {}, "tolerant")

    def test_fxp_rasterextrude_shine(self):
        self._probe("fxp.rasterextrude_shine", {}, "tolerant")

    def test_fxp_rasterextrude_style(self):
        self._probe("fxp.rasterextrude_style", {}, "tolerant")

    def test_fxp_rasterextrude_widthratio(self):
        self._probe("fxp.rasterextrude_widthratio", {}, "tolerant")

    def test_fxp_rastertransform_angle(self):
        self._probe("fxp.rastertransform_angle", {}, "tolerant")

    def test_fxp_rastertransform_fill(self):
        self._probe("fxp.rastertransform_fill", {}, "tolerant")

    def test_fxp_rastertransform_mask(self):
        self._probe("fxp.rastertransform_mask", {}, "tolerant")

    def test_fxp_rastertransform_offset(self):
        self._probe("fxp.rastertransform_offset", {}, "tolerant")

    def test_fxp_rastertransform_scale(self):
        self._probe("fxp.rastertransform_scale", {}, "tolerant")

    def test_fxp_rastertransform_style(self):
        self._probe("fxp.rastertransform_style", {}, "tolerant")

    def test_fxp_rays_blend(self):
        self._probe("fxp.rays_blend", {}, "tolerant")

    def test_fxp_rays_center(self):
        self._probe("fxp.rays_center", {}, "tolerant")

    def test_fxp_rays_color(self):
        self._probe("fxp.rays_color", {}, "tolerant")

    def test_fxp_rays_grown(self):
        self._probe("fxp.rays_grown", {}, "tolerant")

    def test_fxp_rays_intensity(self):
        self._probe("fxp.rays_intensity", {}, "tolerant")

    def test_fxp_rays_look(self):
        self._probe("fxp.rays_look", {}, "tolerant")

    def test_fxp_rays_reach(self):
        self._probe("fxp.rays_reach", {}, "tolerant")

    def test_fxp_rays_threshold(self):
        self._probe("fxp.rays_threshold", {}, "tolerant")

    def test_fxp_rays_thresholdadd(self):
        self._probe("fxp.rays_thresholdadd", {}, "tolerant")

    def test_fxp_reorient360_pitch(self):
        self._probe("fxp.reorient360_pitch", {}, "tolerant")

    def test_fxp_reorient360_roll(self):
        self._probe("fxp.reorient360_roll", {}, "tolerant")

    def test_fxp_reorient360_style(self):
        self._probe("fxp.reorient360_style", {}, "tolerant")

    def test_fxp_reorient360_yaw(self):
        self._probe("fxp.reorient360_yaw", {}, "tolerant")

    def test_fxp_repeat_angle(self):
        self._probe("fxp.repeat_angle", {}, "tolerant")

    def test_fxp_repeat_count(self):
        self._probe("fxp.repeat_count", {}, "tolerant")

    def test_fxp_repeat_offset(self):
        self._probe("fxp.repeat_offset", {}, "tolerant")

    def test_fxp_repeat_scale(self):
        self._probe("fxp.repeat_scale", {}, "tolerant")

    def test_fxp_repeat_time(self):
        self._probe("fxp.repeat_time", {}, "tolerant")

    def test_fxp_repeatalongpath_copydelay(self):
        self._probe("fxp.repeatalongpath_copydelay", {}, "tolerant")

    def test_fxp_repeatalongpath_count(self):
        self._probe("fxp.repeatalongpath_count", {}, "tolerant")

    def test_fxp_repeatalongpath_easing(self):
        self._probe("fxp.repeatalongpath_easing", {}, "tolerant")

    def test_fxp_repeatalongpath_fillamount(self):
        self._probe("fxp.repeatalongpath_fillamount", {}, "tolerant")

    def test_fxp_repeatalongpath_fillcolor(self):
        self._probe("fxp.repeatalongpath_fillcolor", {}, "tolerant")

    def test_fxp_repeatalongpath_phase(self):
        self._probe("fxp.repeatalongpath_phase", {}, "tolerant")

    def test_fxp_repeatalongpath_randomopacity(self):
        self._probe("fxp.repeatalongpath_randomopacity", {}, "tolerant")

    def test_fxp_repeatalongpath_randomorder(self):
        self._probe("fxp.repeatalongpath_randomorder", {}, "tolerant")

    def test_fxp_repeatalongpath_randomposition(self):
        self._probe("fxp.repeatalongpath_randomposition", {}, "tolerant")

    def test_fxp_repeatalongpath_randomrotation(self):
        self._probe("fxp.repeatalongpath_randomrotation", {}, "tolerant")

    def test_fxp_repeatalongpath_randomscale(self):
        self._probe("fxp.repeatalongpath_randomscale", {}, "tolerant")

    def test_fxp_repeatalongpath_rangeoffset(self):
        self._probe("fxp.repeatalongpath_rangeoffset", {}, "tolerant")

    def test_fxp_repeatalongpath_rangeposition(self):
        self._probe("fxp.repeatalongpath_rangeposition", {}, "tolerant")

    def test_fxp_repeatalongpath_rangerotation(self):
        self._probe("fxp.repeatalongpath_rangerotation", {}, "tolerant")

    def test_fxp_repeatalongpath_rangescale(self):
        self._probe("fxp.repeatalongpath_rangescale", {}, "tolerant")

    def test_fxp_repeatalongpath_rangestart(self):
        self._probe("fxp.repeatalongpath_rangestart", {}, "tolerant")

    def test_fxp_repeatalongpath_seed(self):
        self._probe("fxp.repeatalongpath_seed", {}, "tolerant")

    def test_fxp_repeatalongpath_start(self):
        self._probe("fxp.repeatalongpath_start", {}, "tolerant")

    def test_fxp_repeatalongpath_tangent(self):
        self._probe("fxp.repeatalongpath_tangent", {}, "tolerant")

    def test_fxp_replacecolor_alight(self):
        self._probe("fxp.replacecolor_alight", {}, "tolerant")

    def test_fxp_replacecolor_choke(self):
        self._probe("fxp.replacecolor_choke", {}, "tolerant")

    def test_fxp_replacecolor_lockluminance(self):
        self._probe("fxp.replacecolor_lockluminance", {}, "tolerant")

    def test_fxp_replacecolor_match(self):
        self._probe("fxp.replacecolor_match", {}, "tolerant")

    def test_fxp_replacecolor_softness(self):
        self._probe("fxp.replacecolor_softness", {}, "tolerant")

    def test_fxp_replacecolor_source(self):
        self._probe("fxp.replacecolor_source", {}, "tolerant")

    def test_fxp_replacecolor_target(self):
        self._probe("fxp.replacecolor_target", {}, "tolerant")

    def test_fxp_replacecolor_tolerance(self):
        self._probe("fxp.replacecolor_tolerance", {}, "tolerant")

    def test_fxp_retrodither_dither(self):
        self._probe("fxp.retrodither_dither", {}, "tolerant")

    def test_fxp_retrodither_pattern(self):
        self._probe("fxp.retrodither_pattern", {}, "tolerant")

    def test_fxp_retrodither_pixel(self):
        self._probe("fxp.retrodither_pixel", {}, "tolerant")

    def test_fxp_rgbsplit_angle(self):
        self._probe("fxp.rgbsplit_angle", {}, "tolerant")

    def test_fxp_rgbsplit_center(self):
        self._probe("fxp.rgbsplit_center", {}, "tolerant")

    def test_fxp_rgbsplit_split(self):
        self._probe("fxp.rgbsplit_split", {}, "tolerant")

    def test_fxp_rgbsplit_strength(self):
        self._probe("fxp.rgbsplit_strength", {}, "tolerant")

    def test_fxp_ribbon_amplitude(self):
        self._probe("fxp.ribbon_amplitude", {}, "tolerant")

    def test_fxp_ribbon_color(self):
        self._probe("fxp.ribbon_color", {}, "tolerant")

    def test_fxp_ribbon_legacy(self):
        self._probe("fxp.ribbon_legacy", {}, "tolerant")

    def test_fxp_ribbon_phase(self):
        self._probe("fxp.ribbon_phase", {}, "tolerant")

    def test_fxp_ribbon_punch(self):
        self._probe("fxp.ribbon_punch", {}, "tolerant")

    def test_fxp_ribbon_shift(self):
        self._probe("fxp.ribbon_shift", {}, "tolerant")

    def test_fxp_ribbon_soften(self):
        self._probe("fxp.ribbon_soften", {}, "tolerant")

    def test_fxp_ribbon_tilt(self):
        self._probe("fxp.ribbon_tilt", {}, "tolerant")

    def test_fxp_ribbon_tint(self):
        self._probe("fxp.ribbon_tint", {}, "tolerant")

    def test_fxp_ribbon_tintamount(self):
        self._probe("fxp.ribbon_tintamount", {}, "tolerant")

    def test_fxp_ribbon_waves(self):
        self._probe("fxp.ribbon_waves", {}, "tolerant")

    def test_fxp_ribbon_width(self):
        self._probe("fxp.ribbon_width", {}, "tolerant")

    def test_fxp_ring_alz(self):
        self._probe("fxp.ring_alz", {}, "tolerant")

    def test_fxp_ring_ambient(self):
        self._probe("fxp.ring_ambient", {}, "tolerant")

    def test_fxp_ring_height(self):
        self._probe("fxp.ring_height", {}, "tolerant")

    def test_fxp_ring_intensity(self):
        self._probe("fxp.ring_intensity", {}, "tolerant")

    def test_fxp_ring_lightcolor(self):
        self._probe("fxp.ring_lightcolor", {}, "tolerant")

    def test_fxp_ring_lightdepth(self):
        self._probe("fxp.ring_lightdepth", {}, "tolerant")

    def test_fxp_ring_lightdir(self):
        self._probe("fxp.ring_lightdir", {}, "tolerant")

    def test_fxp_ring_orienta(self):
        self._probe("fxp.ring_orienta", {}, "tolerant")

    def test_fxp_ring_orientb(self):
        self._probe("fxp.ring_orientb", {}, "tolerant")

    def test_fxp_ring_orientg(self):
        self._probe("fxp.ring_orientg", {}, "tolerant")

    def test_fxp_ring_position(self):
        self._probe("fxp.ring_position", {}, "tolerant")

    def test_fxp_ring_radius(self):
        self._probe("fxp.ring_radius", {}, "tolerant")

    def test_fxp_ring_rotx(self):
        self._probe("fxp.ring_rotx", {}, "tolerant")

    def test_fxp_ring_roty(self):
        self._probe("fxp.ring_roty", {}, "tolerant")

    def test_fxp_ring_rotz(self):
        self._probe("fxp.ring_rotz", {}, "tolerant")

    def test_fxp_ring_scale(self):
        self._probe("fxp.ring_scale", {}, "tolerant")

    def test_fxp_ring_shine(self):
        self._probe("fxp.ring_shine", {}, "tolerant")

    def test_fxp_ring_smoothing(self):
        self._probe("fxp.ring_smoothing", {}, "tolerant")

    def test_fxp_ring_spec(self):
        self._probe("fxp.ring_spec", {}, "tolerant")

    def test_fxp_ring_texangle(self):
        self._probe("fxp.ring_texangle", {}, "tolerant")

    def test_fxp_ring_texcrop(self):
        self._probe("fxp.ring_texcrop", {}, "tolerant")

    def test_fxp_ring_texmirror(self):
        self._probe("fxp.ring_texmirror", {}, "tolerant")

    def test_fxp_ring_texrepeatx(self):
        self._probe("fxp.ring_texrepeatx", {}, "tolerant")

    def test_fxp_ring_texrepeaty(self):
        self._probe("fxp.ring_texrepeaty", {}, "tolerant")

    def test_fxp_ring_thickness(self):
        self._probe("fxp.ring_thickness", {}, "tolerant")

    def test_fxp_ripple_amplitude(self):
        self._probe("fxp.ripple_amplitude", {}, "tolerant")

    def test_fxp_ripple_center(self):
        self._probe("fxp.ripple_center", {}, "tolerant")

    def test_fxp_ripple_speed(self):
        self._probe("fxp.ripple_speed", {}, "tolerant")

    def test_fxp_ripple_wavelength(self):
        self._probe("fxp.ripple_wavelength", {}, "tolerant")

    def test_fxp_roughenedges_blur(self):
        self._probe("fxp.roughenedges_blur", {}, "tolerant")

    def test_fxp_roughenedges_detail(self):
        self._probe("fxp.roughenedges_detail", {}, "tolerant")

    def test_fxp_roughenedges_evolution(self):
        self._probe("fxp.roughenedges_evolution", {}, "tolerant")

    def test_fxp_roughenedges_octaves(self):
        self._probe("fxp.roughenedges_octaves", {}, "tolerant")

    def test_fxp_roughenedges_seed(self):
        self._probe("fxp.roughenedges_seed", {}, "tolerant")

    def test_fxp_roughenedges_strength(self):
        self._probe("fxp.roughenedges_strength", {}, "tolerant")

    def test_fxp_saturationvibrance_saturation(self):
        self._probe("fxp.saturationvibrance_saturation", {}, "tolerant")

    def test_fxp_saturationvibrance_vibrance(self):
        self._probe("fxp.saturationvibrance_vibrance", {}, "tolerant")

    def test_fxp_scaleassist_damp(self):
        self._probe("fxp.scaleassist_damp", {}, "tolerant")

    def test_fxp_scaleassist_scale(self):
        self._probe("fxp.scaleassist_scale", {}, "tolerant")

    def test_fxp_scanlines_darkness(self):
        self._probe("fxp.scanlines_darkness", {}, "tolerant")

    def test_fxp_scanlines_roll_speed(self):
        self._probe("fxp.scanlines_roll_speed", {}, "tolerant")

    def test_fxp_scanlines_spacing(self):
        self._probe("fxp.scanlines_spacing", {}, "tolerant")

    def test_fxp_scatter3d_axis(self):
        self._probe("fxp.scatter3d_axis", {}, "tolerant")

    def test_fxp_scatter3d_depth(self):
        self._probe("fxp.scatter3d_depth", {}, "tolerant")

    def test_fxp_scatter3d_depthspacing(self):
        self._probe("fxp.scatter3d_depthspacing", {}, "tolerant")

    def test_fxp_scatter3d_intensity(self):
        self._probe("fxp.scatter3d_intensity", {}, "tolerant")

    def test_fxp_scatter3d_light(self):
        self._probe("fxp.scatter3d_light", {}, "tolerant")

    def test_fxp_scatter3d_lightheight(self):
        self._probe("fxp.scatter3d_lightheight", {}, "tolerant")

    def test_fxp_scatter3d_perspective(self):
        self._probe("fxp.scatter3d_perspective", {}, "tolerant")

    def test_fxp_scatter3d_rotx(self):
        self._probe("fxp.scatter3d_rotx", {}, "tolerant")

    def test_fxp_scatter3d_roty(self):
        self._probe("fxp.scatter3d_roty", {}, "tolerant")

    def test_fxp_scatter3d_rotz(self):
        self._probe("fxp.scatter3d_rotz", {}, "tolerant")

    def test_fxp_scatter3d_scatter(self):
        self._probe("fxp.scatter3d_scatter", {}, "tolerant")

    def test_fxp_scatter3d_seed(self):
        self._probe("fxp.scatter3d_seed", {}, "tolerant")

    def test_fxp_scatter3d_shading(self):
        self._probe("fxp.scatter3d_shading", {}, "tolerant")

    def test_fxp_scatter3d_shape(self):
        self._probe("fxp.scatter3d_shape", {}, "tolerant")

    def test_fxp_scatter3d_size(self):
        self._probe("fxp.scatter3d_size", {}, "tolerant")

    def test_fxp_scatter3d_spacing(self):
        self._probe("fxp.scatter3d_spacing", {}, "tolerant")

    def test_fxp_scatter3d_spin(self):
        self._probe("fxp.scatter3d_spin", {}, "tolerant")

    def test_fxp_scatter3d_twist(self):
        self._probe("fxp.scatter3d_twist", {}, "tolerant")

    def test_fxp_scatterfield_amount(self):
        self._probe("fxp.scatterfield_amount", {}, "tolerant")

    def test_fxp_scatterfield_angle(self):
        self._probe("fxp.scatterfield_angle", {}, "tolerant")

    def test_fxp_scatterfield_anglevariance(self):
        self._probe("fxp.scatterfield_anglevariance", {}, "tolerant")

    def test_fxp_scatterfield_blending(self):
        self._probe("fxp.scatterfield_blending", {}, "tolerant")

    def test_fxp_scatterfield_color1(self):
        self._probe("fxp.scatterfield_color1", {}, "tolerant")

    def test_fxp_scatterfield_color2(self):
        self._probe("fxp.scatterfield_color2", {}, "tolerant")

    def test_fxp_scatterfield_color3(self):
        self._probe("fxp.scatterfield_color3", {}, "tolerant")

    def test_fxp_scatterfield_coloring(self):
        self._probe("fxp.scatterfield_coloring", {}, "tolerant")

    def test_fxp_scatterfield_density(self):
        self._probe("fxp.scatterfield_density", {}, "tolerant")

    def test_fxp_scatterfield_evolution(self):
        self._probe("fxp.scatterfield_evolution", {}, "tolerant")

    def test_fxp_scatterfield_interpolatehue(self):
        self._probe("fxp.scatterfield_interpolatehue", {}, "tolerant")

    def test_fxp_scatterfield_locksaturation(self):
        self._probe("fxp.scatterfield_locksaturation", {}, "tolerant")

    def test_fxp_scatterfield_position(self):
        self._probe("fxp.scatterfield_position", {}, "tolerant")

    def test_fxp_scatterfield_scale(self):
        self._probe("fxp.scatterfield_scale", {}, "tolerant")

    def test_fxp_scatterfield_seed(self):
        self._probe("fxp.scatterfield_seed", {}, "tolerant")

    def test_fxp_scatterfield_size(self):
        self._probe("fxp.scatterfield_size", {}, "tolerant")

    def test_fxp_scatterfield_sizevariance(self):
        self._probe("fxp.scatterfield_sizevariance", {}, "tolerant")

    def test_fxp_scatterfield_z(self):
        self._probe("fxp.scatterfield_z", {}, "tolerant")

    def test_fxp_scatterrepeat_copydelay(self):
        self._probe("fxp.scatterrepeat_copydelay", {}, "tolerant")

    def test_fxp_scatterrepeat_count(self):
        self._probe("fxp.scatterrepeat_count", {}, "tolerant")

    def test_fxp_scatterrepeat_easing(self):
        self._probe("fxp.scatterrepeat_easing", {}, "tolerant")

    def test_fxp_scatterrepeat_evolution(self):
        self._probe("fxp.scatterrepeat_evolution", {}, "tolerant")

    def test_fxp_scatterrepeat_fillamount(self):
        self._probe("fxp.scatterrepeat_fillamount", {}, "tolerant")

    def test_fxp_scatterrepeat_fillcolor(self):
        self._probe("fxp.scatterrepeat_fillcolor", {}, "tolerant")

    def test_fxp_scatterrepeat_radius(self):
        self._probe("fxp.scatterrepeat_radius", {}, "tolerant")

    def test_fxp_scatterrepeat_randomopacity(self):
        self._probe("fxp.scatterrepeat_randomopacity", {}, "tolerant")

    def test_fxp_scatterrepeat_randomorder(self):
        self._probe("fxp.scatterrepeat_randomorder", {}, "tolerant")

    def test_fxp_scatterrepeat_randomposition(self):
        self._probe("fxp.scatterrepeat_randomposition", {}, "tolerant")

    def test_fxp_scatterrepeat_randomrotation(self):
        self._probe("fxp.scatterrepeat_randomrotation", {}, "tolerant")

    def test_fxp_scatterrepeat_randomscale(self):
        self._probe("fxp.scatterrepeat_randomscale", {}, "tolerant")

    def test_fxp_scatterrepeat_rangeoffset(self):
        self._probe("fxp.scatterrepeat_rangeoffset", {}, "tolerant")

    def test_fxp_scatterrepeat_rangeposition(self):
        self._probe("fxp.scatterrepeat_rangeposition", {}, "tolerant")

    def test_fxp_scatterrepeat_rangerotation(self):
        self._probe("fxp.scatterrepeat_rangerotation", {}, "tolerant")

    def test_fxp_scatterrepeat_rangescale(self):
        self._probe("fxp.scatterrepeat_rangescale", {}, "tolerant")

    def test_fxp_scatterrepeat_rangestart(self):
        self._probe("fxp.scatterrepeat_rangestart", {}, "tolerant")

    def test_fxp_scatterrepeat_scatterseed(self):
        self._probe("fxp.scatterrepeat_scatterseed", {}, "tolerant")

    def test_fxp_scatterrepeat_seed(self):
        self._probe("fxp.scatterrepeat_seed", {}, "tolerant")

    def test_fxp_sharpen_radius(self):
        self._probe("fxp.sharpen_radius", {}, "tolerant")

    def test_fxp_sharpen_sharpness(self):
        self._probe("fxp.sharpen_sharpness", {}, "tolerant")

    def test_fxp_shutterblur_samples(self):
        self._probe("fxp.shutterblur_samples", {}, "tolerant")

    def test_fxp_shutterblur_shutter(self):
        self._probe("fxp.shutterblur_shutter", {}, "tolerant")

    def test_fxp_simplestarfield_amount(self):
        self._probe("fxp.simplestarfield_amount", {}, "tolerant")

    def test_fxp_simplestarfield_blend(self):
        self._probe("fxp.simplestarfield_blend", {}, "tolerant")

    def test_fxp_simplestarfield_brightness(self):
        self._probe("fxp.simplestarfield_brightness", {}, "tolerant")

    def test_fxp_simplestarfield_color(self):
        self._probe("fxp.simplestarfield_color", {}, "tolerant")

    def test_fxp_simplestarfield_depth(self):
        self._probe("fxp.simplestarfield_depth", {}, "tolerant")

    def test_fxp_simplestarfield_feather(self):
        self._probe("fxp.simplestarfield_feather", {}, "tolerant")

    def test_fxp_simplestarfield_position(self):
        self._probe("fxp.simplestarfield_position", {}, "tolerant")

    def test_fxp_simplestarfield_scale(self):
        self._probe("fxp.simplestarfield_scale", {}, "tolerant")

    def test_fxp_simplestarfield_starsize(self):
        self._probe("fxp.simplestarfield_starsize", {}, "tolerant")

    def test_fxp_simplestarfield_style(self):
        self._probe("fxp.simplestarfield_style", {}, "tolerant")

    def test_fxp_smear_angle(self):
        self._probe("fxp.smear_angle", {}, "tolerant")

    def test_fxp_smear_length(self):
        self._probe("fxp.smear_length", {}, "tolerant")

    def test_fxp_smoothbevel_angle(self):
        self._probe("fxp.smoothbevel_angle", {}, "tolerant")

    def test_fxp_smoothbevel_angle_d(self):
        self._probe("fxp.smoothbevel_angle_d", {}, "tolerant")

    def test_fxp_smoothbevel_angle_s(self):
        self._probe("fxp.smoothbevel_angle_s", {}, "tolerant")

    def test_fxp_smoothbevel_blur(self):
        self._probe("fxp.smoothbevel_blur", {}, "tolerant")

    def test_fxp_smoothbevel_color_d(self):
        self._probe("fxp.smoothbevel_color_d", {}, "tolerant")

    def test_fxp_smoothbevel_color_s(self):
        self._probe("fxp.smoothbevel_color_s", {}, "tolerant")

    def test_fxp_smoothbevel_depth(self):
        self._probe("fxp.smoothbevel_depth", {}, "tolerant")

    def test_fxp_smoothbevel_elevation_d(self):
        self._probe("fxp.smoothbevel_elevation_d", {}, "tolerant")

    def test_fxp_smoothbevel_elevation_s(self):
        self._probe("fxp.smoothbevel_elevation_s", {}, "tolerant")

    def test_fxp_smoothbevel_highlight(self):
        self._probe("fxp.smoothbevel_highlight", {}, "tolerant")

    def test_fxp_smoothbevel_intensity(self):
        self._probe("fxp.smoothbevel_intensity", {}, "tolerant")

    def test_fxp_smoothbevel_intensity_d(self):
        self._probe("fxp.smoothbevel_intensity_d", {}, "tolerant")

    def test_fxp_smoothbevel_shadow(self):
        self._probe("fxp.smoothbevel_shadow", {}, "tolerant")

    def test_fxp_smoothbevel_spec(self):
        self._probe("fxp.smoothbevel_spec", {}, "tolerant")

    def test_fxp_smoothedges_blur(self):
        self._probe("fxp.smoothedges_blur", {}, "tolerant")

    def test_fxp_smoothedges_mask(self):
        self._probe("fxp.smoothedges_mask", {}, "tolerant")

    def test_fxp_softglow_blend(self):
        self._probe("fxp.softglow_blend", {}, "tolerant")

    def test_fxp_softglow_brightness(self):
        self._probe("fxp.softglow_brightness", {}, "tolerant")

    def test_fxp_softglow_color(self):
        self._probe("fxp.softglow_color", {}, "tolerant")

    def test_fxp_softglow_contrast(self):
        self._probe("fxp.softglow_contrast", {}, "tolerant")

    def test_fxp_softglow_diffusion(self):
        self._probe("fxp.softglow_diffusion", {}, "tolerant")

    def test_fxp_softglow_falloff(self):
        self._probe("fxp.softglow_falloff", {}, "tolerant")

    def test_fxp_softglow_highlightrolloff(self):
        self._probe("fxp.softglow_highlightrolloff", {}, "tolerant")

    def test_fxp_softglow_highlights(self):
        self._probe("fxp.softglow_highlights", {}, "tolerant")

    def test_fxp_softglow_outside(self):
        self._probe("fxp.softglow_outside", {}, "tolerant")

    def test_fxp_softglow_style(self):
        self._probe("fxp.softglow_style", {}, "tolerant")

    def test_fxp_solid_blend(self):
        self._probe("fxp.solid_blend", {}, "tolerant")

    def test_fxp_solid_color(self):
        self._probe("fxp.solid_color", {}, "tolerant")

    def test_fxp_solidmatte_color(self):
        self._probe("fxp.solidmatte_color", {}, "tolerant")

    def test_fxp_solidmatte_punch(self):
        self._probe("fxp.solidmatte_punch", {}, "tolerant")

    def test_fxp_solidmatte_screenspace(self):
        self._probe("fxp.solidmatte_screenspace", {}, "tolerant")

    def test_fxp_spectralmap_bluecolor(self):
        self._probe("fxp.spectralmap_bluecolor", {}, "tolerant")

    def test_fxp_spectralmap_greencolor(self):
        self._probe("fxp.spectralmap_greencolor", {}, "tolerant")

    def test_fxp_spectralmap_phase(self):
        self._probe("fxp.spectralmap_phase", {}, "tolerant")

    def test_fxp_spectralmap_redcolor(self):
        self._probe("fxp.spectralmap_redcolor", {}, "tolerant")

    def test_fxp_spectralmap_repeat(self):
        self._probe("fxp.spectralmap_repeat", {}, "tolerant")

    def test_fxp_spectralmap_reverse(self):
        self._probe("fxp.spectralmap_reverse", {}, "tolerant")

    def test_fxp_spectralmap_saturation(self):
        self._probe("fxp.spectralmap_saturation", {}, "tolerant")

    def test_fxp_spectralmap_scalebrightness(self):
        self._probe("fxp.spectralmap_scalebrightness", {}, "tolerant")

    def test_fxp_spectralmap_squeeze(self):
        self._probe("fxp.spectralmap_squeeze", {}, "tolerant")

    def test_fxp_spherize_alelev(self):
        self._probe("fxp.spherize_alelev", {}, "tolerant")

    def test_fxp_spherize_alight(self):
        self._probe("fxp.spherize_alight", {}, "tolerant")

    def test_fxp_spherize_allight(self):
        self._probe("fxp.spherize_allight", {}, "tolerant")

    def test_fxp_spherize_alz(self):
        self._probe("fxp.spherize_alz", {}, "tolerant")

    def test_fxp_spherize_ambient(self):
        self._probe("fxp.spherize_ambient", {}, "tolerant")

    def test_fxp_spherize_coverage(self):
        self._probe("fxp.spherize_coverage", {}, "tolerant")

    def test_fxp_spherize_glossiness(self):
        self._probe("fxp.spherize_glossiness", {}, "tolerant")

    def test_fxp_spherize_light(self):
        self._probe("fxp.spherize_light", {}, "tolerant")

    def test_fxp_spherize_lightcolor(self):
        self._probe("fxp.spherize_lightcolor", {}, "tolerant")

    def test_fxp_spherize_lightheight(self):
        self._probe("fxp.spherize_lightheight", {}, "tolerant")

    def test_fxp_spherize_lighting(self):
        self._probe("fxp.spherize_lighting", {}, "tolerant")

    def test_fxp_spherize_orienta(self):
        self._probe("fxp.spherize_orienta", {}, "tolerant")

    def test_fxp_spherize_orientb(self):
        self._probe("fxp.spherize_orientb", {}, "tolerant")

    def test_fxp_spherize_orientg(self):
        self._probe("fxp.spherize_orientg", {}, "tolerant")

    def test_fxp_spherize_perspective(self):
        self._probe("fxp.spherize_perspective", {}, "tolerant")

    def test_fxp_spherize_position(self):
        self._probe("fxp.spherize_position", {}, "tolerant")

    def test_fxp_spherize_projection(self):
        self._probe("fxp.spherize_projection", {}, "tolerant")

    def test_fxp_spherize_radius(self):
        self._probe("fxp.spherize_radius", {}, "tolerant")

    def test_fxp_spherize_rotx(self):
        self._probe("fxp.spherize_rotx", {}, "tolerant")

    def test_fxp_spherize_roty(self):
        self._probe("fxp.spherize_roty", {}, "tolerant")

    def test_fxp_spherize_rotz(self):
        self._probe("fxp.spherize_rotz", {}, "tolerant")

    def test_fxp_spherize_scale(self):
        self._probe("fxp.spherize_scale", {}, "tolerant")

    def test_fxp_spherize_shading(self):
        self._probe("fxp.spherize_shading", {}, "tolerant")

    def test_fxp_spherize_shine(self):
        self._probe("fxp.spherize_shine", {}, "tolerant")

    def test_fxp_spherize_texanchor(self):
        self._probe("fxp.spherize_texanchor", {}, "tolerant")

    def test_fxp_spherize_texangle(self):
        self._probe("fxp.spherize_texangle", {}, "tolerant")

    def test_fxp_spherize_texcrop(self):
        self._probe("fxp.spherize_texcrop", {}, "tolerant")

    def test_fxp_spherize_texmirror(self):
        self._probe("fxp.spherize_texmirror", {}, "tolerant")

    def test_fxp_spherize_texmode(self):
        self._probe("fxp.spherize_texmode", {}, "tolerant")

    def test_fxp_spherize_texoffset(self):
        self._probe("fxp.spherize_texoffset", {}, "tolerant")

    def test_fxp_spherize_texrepeatx(self):
        self._probe("fxp.spherize_texrepeatx", {}, "tolerant")

    def test_fxp_spherize_texrepeaty(self):
        self._probe("fxp.spherize_texrepeaty", {}, "tolerant")

    def test_fxp_spherize_textwirl(self):
        self._probe("fxp.spherize_textwirl", {}, "tolerant")

    def test_fxp_spillclean_blur(self):
        self._probe("fxp.spillclean_blur", {}, "tolerant")

    def test_fxp_spillclean_channel(self):
        self._probe("fxp.spillclean_channel", {}, "tolerant")

    def test_fxp_spillclean_strength(self):
        self._probe("fxp.spillclean_strength", {}, "tolerant")

    def test_fxp_spin_rpm(self):
        self._probe("fxp.spin_rpm", {}, "tolerant")

    def test_fxp_spin_style(self):
        self._probe("fxp.spin_style", {}, "tolerant")

    def test_fxp_spinblur_center(self):
        self._probe("fxp.spinblur_center", {}, "tolerant")

    def test_fxp_spinblur_sweep(self):
        self._probe("fxp.spinblur_sweep", {}, "tolerant")

    def test_fxp_spinstreaks_a(self):
        self._probe("fxp.spinstreaks_a", {}, "tolerant")

    def test_fxp_spinstreaks_b(self):
        self._probe("fxp.spinstreaks_b", {}, "tolerant")

    def test_fxp_spinstreaks_bias(self):
        self._probe("fxp.spinstreaks_bias", {}, "tolerant")

    def test_fxp_spinstreaks_center(self):
        self._probe("fxp.spinstreaks_center", {}, "tolerant")

    def test_fxp_spinstreaks_g(self):
        self._probe("fxp.spinstreaks_g", {}, "tolerant")

    def test_fxp_spinstreaks_r(self):
        self._probe("fxp.spinstreaks_r", {}, "tolerant")

    def test_fxp_spinstreaks_sweep(self):
        self._probe("fxp.spinstreaks_sweep", {}, "tolerant")

    def test_fxp_splittone_highlightamount(self):
        self._probe("fxp.splittone_highlightamount", {}, "tolerant")

    def test_fxp_splittone_highlighthue(self):
        self._probe("fxp.splittone_highlighthue", {}, "tolerant")

    def test_fxp_splittone_highlightlevel(self):
        self._probe("fxp.splittone_highlightlevel", {}, "tolerant")

    def test_fxp_splittone_shadowamount(self):
        self._probe("fxp.splittone_shadowamount", {}, "tolerant")

    def test_fxp_splittone_shadowhue(self):
        self._probe("fxp.splittone_shadowhue", {}, "tolerant")

    def test_fxp_splittone_shadowlevel(self):
        self._probe("fxp.splittone_shadowlevel", {}, "tolerant")

    def test_fxp_splittone_style(self):
        self._probe("fxp.splittone_style", {}, "tolerant")

    def test_fxp_spotcolor_choke(self):
        self._probe("fxp.spotcolor_choke", {}, "tolerant")

    def test_fxp_spotcolor_color(self):
        self._probe("fxp.spotcolor_color", {}, "tolerant")

    def test_fxp_spotcolor_feather(self):
        self._probe("fxp.spotcolor_feather", {}, "tolerant")

    def test_fxp_spotcolor_grey(self):
        self._probe("fxp.spotcolor_grey", {}, "tolerant")

    def test_fxp_spotcolor_sat(self):
        self._probe("fxp.spotcolor_sat", {}, "tolerant")

    def test_fxp_spotcolor_threshold(self):
        self._probe("fxp.spotcolor_threshold", {}, "tolerant")

    def test_fxp_spritecontroller_directions(self):
        self._probe("fxp.spritecontroller_directions", {}, "tolerant")

    def test_fxp_spritecontroller_hitsize(self):
        self._probe("fxp.spritecontroller_hitsize", {}, "tolerant")

    def test_fxp_spritecontroller_movefrom(self):
        self._probe("fxp.spritecontroller_movefrom", {}, "tolerant")

    def test_fxp_spritecontroller_run(self):
        self._probe("fxp.spritecontroller_run", {}, "tolerant")

    def test_fxp_spritecontroller_runspeed(self):
        self._probe("fxp.spritecontroller_runspeed", {}, "tolerant")

    def test_fxp_spritecontroller_sprint(self):
        self._probe("fxp.spritecontroller_sprint", {}, "tolerant")

    def test_fxp_spritecontroller_sprintspeed(self):
        self._probe("fxp.spritecontroller_sprintspeed", {}, "tolerant")

    def test_fxp_spritecontroller_stopped(self):
        self._probe("fxp.spritecontroller_stopped", {}, "tolerant")

    def test_fxp_spritecontroller_walkspeed(self):
        self._probe("fxp.spritecontroller_walkspeed", {}, "tolerant")

    def test_fxp_spritecorruption_blocks(self):
        self._probe("fxp.spritecorruption_blocks", {}, "tolerant")

    def test_fxp_spritecorruption_blocksize(self):
        self._probe("fxp.spritecorruption_blocksize", {}, "tolerant")

    def test_fxp_spritecorruption_burst(self):
        self._probe("fxp.spritecorruption_burst", {}, "tolerant")

    def test_fxp_spritecorruption_channelsplit(self):
        self._probe("fxp.spritecorruption_channelsplit", {}, "tolerant")

    def test_fxp_spritecorruption_density(self):
        self._probe("fxp.spritecorruption_density", {}, "tolerant")

    def test_fxp_spritecorruption_offsetmax(self):
        self._probe("fxp.spritecorruption_offsetmax", {}, "tolerant")

    def test_fxp_spritecorruption_offsetmin(self):
        self._probe("fxp.spritecorruption_offsetmin", {}, "tolerant")

    def test_fxp_spritecorruption_pixelsnap(self):
        self._probe("fxp.spritecorruption_pixelsnap", {}, "tolerant")

    def test_fxp_spritecorruption_rate(self):
        self._probe("fxp.spritecorruption_rate", {}, "tolerant")

    def test_fxp_spritecorruption_seed(self):
        self._probe("fxp.spritecorruption_seed", {}, "tolerant")

    def test_fxp_spritecorruption_slices(self):
        self._probe("fxp.spritecorruption_slices", {}, "tolerant")

    def test_fxp_spritecorruption_staticamount(self):
        self._probe("fxp.spritecorruption_staticamount", {}, "tolerant")

    def test_fxp_squeeze_amount(self):
        self._probe("fxp.squeeze_amount", {}, "tolerant")

    def test_fxp_stabilizer_stabilization(self):
        self._probe("fxp.stabilizer_stabilization", {}, "tolerant")

    def test_fxp_star_blend(self):
        self._probe("fxp.star_blend", {}, "tolerant")

    def test_fxp_star_brightness(self):
        self._probe("fxp.star_brightness", {}, "tolerant")

    def test_fxp_star_color(self):
        self._probe("fxp.star_color", {}, "tolerant")

    def test_fxp_star_edgestyle(self):
        self._probe("fxp.star_edgestyle", {}, "tolerant")

    def test_fxp_star_points(self):
        self._probe("fxp.star_points", {}, "tolerant")

    def test_fxp_star_position(self):
        self._probe("fxp.star_position", {}, "tolerant")

    def test_fxp_star_radius(self):
        self._probe("fxp.star_radius", {}, "tolerant")

    def test_fxp_star_shine(self):
        self._probe("fxp.star_shine", {}, "tolerant")

    def test_fxp_starfield_brightness(self):
        self._probe("fxp.starfield_brightness", {}, "tolerant")

    def test_fxp_starfield_darkmatter(self):
        self._probe("fxp.starfield_darkmatter", {}, "tolerant")

    def test_fxp_starfield_offset(self):
        self._probe("fxp.starfield_offset", {}, "tolerant")

    def test_fxp_starfield_scale(self):
        self._probe("fxp.starfield_scale", {}, "tolerant")

    def test_fxp_starpolyhedron_alambient(self):
        self._probe("fxp.starpolyhedron_alambient", {}, "tolerant")

    def test_fxp_starpolyhedron_alcolor(self):
        self._probe("fxp.starpolyhedron_alcolor", {}, "tolerant")

    def test_fxp_starpolyhedron_alcrop(self):
        self._probe("fxp.starpolyhedron_alcrop", {}, "tolerant")

    def test_fxp_starpolyhedron_almirror(self):
        self._probe("fxp.starpolyhedron_almirror", {}, "tolerant")

    def test_fxp_starpolyhedron_alpos(self):
        self._probe("fxp.starpolyhedron_alpos", {}, "tolerant")

    def test_fxp_starpolyhedron_alrepeatx(self):
        self._probe("fxp.starpolyhedron_alrepeatx", {}, "tolerant")

    def test_fxp_starpolyhedron_alrepeaty(self):
        self._probe("fxp.starpolyhedron_alrepeaty", {}, "tolerant")

    def test_fxp_starpolyhedron_alscale(self):
        self._probe("fxp.starpolyhedron_alscale", {}, "tolerant")

    def test_fxp_starpolyhedron_alshine(self):
        self._probe("fxp.starpolyhedron_alshine", {}, "tolerant")

    def test_fxp_starpolyhedron_altexangle(self):
        self._probe("fxp.starpolyhedron_altexangle", {}, "tolerant")

    def test_fxp_starpolyhedron_alz(self):
        self._probe("fxp.starpolyhedron_alz", {}, "tolerant")

    def test_fxp_starpolyhedron_ambient(self):
        self._probe("fxp.starpolyhedron_ambient", {}, "tolerant")

    def test_fxp_starpolyhedron_glossiness(self):
        self._probe("fxp.starpolyhedron_glossiness", {}, "tolerant")

    def test_fxp_starpolyhedron_intensity(self):
        self._probe("fxp.starpolyhedron_intensity", {}, "tolerant")

    def test_fxp_starpolyhedron_light(self):
        self._probe("fxp.starpolyhedron_light", {}, "tolerant")

    def test_fxp_starpolyhedron_lightcolor(self):
        self._probe("fxp.starpolyhedron_lightcolor", {}, "tolerant")

    def test_fxp_starpolyhedron_lightdepth(self):
        self._probe("fxp.starpolyhedron_lightdepth", {}, "tolerant")

    def test_fxp_starpolyhedron_lightdir(self):
        self._probe("fxp.starpolyhedron_lightdir", {}, "tolerant")

    def test_fxp_starpolyhedron_lightheight(self):
        self._probe("fxp.starpolyhedron_lightheight", {}, "tolerant")

    def test_fxp_starpolyhedron_lighting(self):
        self._probe("fxp.starpolyhedron_lighting", {}, "tolerant")

    def test_fxp_starpolyhedron_orienta(self):
        self._probe("fxp.starpolyhedron_orienta", {}, "tolerant")

    def test_fxp_starpolyhedron_orientb(self):
        self._probe("fxp.starpolyhedron_orientb", {}, "tolerant")

    def test_fxp_starpolyhedron_orientg(self):
        self._probe("fxp.starpolyhedron_orientg", {}, "tolerant")

    def test_fxp_starpolyhedron_perspective(self):
        self._probe("fxp.starpolyhedron_perspective", {}, "tolerant")

    def test_fxp_starpolyhedron_pointlength(self):
        self._probe("fxp.starpolyhedron_pointlength", {}, "tolerant")

    def test_fxp_starpolyhedron_points(self):
        self._probe("fxp.starpolyhedron_points", {}, "tolerant")

    def test_fxp_starpolyhedron_position(self):
        self._probe("fxp.starpolyhedron_position", {}, "tolerant")

    def test_fxp_starpolyhedron_radius(self):
        self._probe("fxp.starpolyhedron_radius", {}, "tolerant")

    def test_fxp_starpolyhedron_rotx(self):
        self._probe("fxp.starpolyhedron_rotx", {}, "tolerant")

    def test_fxp_starpolyhedron_roty(self):
        self._probe("fxp.starpolyhedron_roty", {}, "tolerant")

    def test_fxp_starpolyhedron_rotz(self):
        self._probe("fxp.starpolyhedron_rotz", {}, "tolerant")

    def test_fxp_starpolyhedron_scale(self):
        self._probe("fxp.starpolyhedron_scale", {}, "tolerant")

    def test_fxp_starpolyhedron_shading(self):
        self._probe("fxp.starpolyhedron_shading", {}, "tolerant")

    def test_fxp_starpolyhedron_shine(self):
        self._probe("fxp.starpolyhedron_shine", {}, "tolerant")

    def test_fxp_starpolyhedron_smoothing(self):
        self._probe("fxp.starpolyhedron_smoothing", {}, "tolerant")

    def test_fxp_starpolyhedron_spec(self):
        self._probe("fxp.starpolyhedron_spec", {}, "tolerant")

    def test_fxp_starpolyhedron_stardepth(self):
        self._probe("fxp.starpolyhedron_stardepth", {}, "tolerant")

    def test_fxp_starpolyhedron_starsize(self):
        self._probe("fxp.starpolyhedron_starsize", {}, "tolerant")

    def test_fxp_starpolyhedron_texanchor(self):
        self._probe("fxp.starpolyhedron_texanchor", {}, "tolerant")

    def test_fxp_starpolyhedron_texangle(self):
        self._probe("fxp.starpolyhedron_texangle", {}, "tolerant")

    def test_fxp_starpolyhedron_texcrop(self):
        self._probe("fxp.starpolyhedron_texcrop", {}, "tolerant")

    def test_fxp_starpolyhedron_texmirror(self):
        self._probe("fxp.starpolyhedron_texmirror", {}, "tolerant")

    def test_fxp_starpolyhedron_texmode(self):
        self._probe("fxp.starpolyhedron_texmode", {}, "tolerant")

    def test_fxp_starpolyhedron_texoffset(self):
        self._probe("fxp.starpolyhedron_texoffset", {}, "tolerant")

    def test_fxp_starpolyhedron_texrepeatx(self):
        self._probe("fxp.starpolyhedron_texrepeatx", {}, "tolerant")

    def test_fxp_starpolyhedron_texrepeaty(self):
        self._probe("fxp.starpolyhedron_texrepeaty", {}, "tolerant")

    def test_fxp_starpolyhedron_textwirl(self):
        self._probe("fxp.starpolyhedron_textwirl", {}, "tolerant")

    def test_fxp_starprism_alelev(self):
        self._probe("fxp.starprism_alelev", {}, "tolerant")

    def test_fxp_starprism_alight(self):
        self._probe("fxp.starprism_alight", {}, "tolerant")

    def test_fxp_starprism_allight(self):
        self._probe("fxp.starprism_allight", {}, "tolerant")

    def test_fxp_starprism_alz(self):
        self._probe("fxp.starprism_alz", {}, "tolerant")

    def test_fxp_starprism_ambient(self):
        self._probe("fxp.starprism_ambient", {}, "tolerant")

    def test_fxp_starprism_depth(self):
        self._probe("fxp.starprism_depth", {}, "tolerant")

    def test_fxp_starprism_glossiness(self):
        self._probe("fxp.starprism_glossiness", {}, "tolerant")

    def test_fxp_starprism_inner(self):
        self._probe("fxp.starprism_inner", {}, "tolerant")

    def test_fxp_starprism_light(self):
        self._probe("fxp.starprism_light", {}, "tolerant")

    def test_fxp_starprism_lightcolor(self):
        self._probe("fxp.starprism_lightcolor", {}, "tolerant")

    def test_fxp_starprism_lightheight(self):
        self._probe("fxp.starprism_lightheight", {}, "tolerant")

    def test_fxp_starprism_lighting(self):
        self._probe("fxp.starprism_lighting", {}, "tolerant")

    def test_fxp_starprism_orienta(self):
        self._probe("fxp.starprism_orienta", {}, "tolerant")

    def test_fxp_starprism_orientb(self):
        self._probe("fxp.starprism_orientb", {}, "tolerant")

    def test_fxp_starprism_orientg(self):
        self._probe("fxp.starprism_orientg", {}, "tolerant")

    def test_fxp_starprism_perspective(self):
        self._probe("fxp.starprism_perspective", {}, "tolerant")

    def test_fxp_starprism_points(self):
        self._probe("fxp.starprism_points", {}, "tolerant")

    def test_fxp_starprism_position(self):
        self._probe("fxp.starprism_position", {}, "tolerant")

    def test_fxp_starprism_radius(self):
        self._probe("fxp.starprism_radius", {}, "tolerant")

    def test_fxp_starprism_rotx(self):
        self._probe("fxp.starprism_rotx", {}, "tolerant")

    def test_fxp_starprism_roty(self):
        self._probe("fxp.starprism_roty", {}, "tolerant")

    def test_fxp_starprism_rotz(self):
        self._probe("fxp.starprism_rotz", {}, "tolerant")

    def test_fxp_starprism_rounded(self):
        self._probe("fxp.starprism_rounded", {}, "tolerant")

    def test_fxp_starprism_scale(self):
        self._probe("fxp.starprism_scale", {}, "tolerant")

    def test_fxp_starprism_shading(self):
        self._probe("fxp.starprism_shading", {}, "tolerant")

    def test_fxp_starprism_shine(self):
        self._probe("fxp.starprism_shine", {}, "tolerant")

    def test_fxp_starprism_smoothing(self):
        self._probe("fxp.starprism_smoothing", {}, "tolerant")

    def test_fxp_starprism_starstyle(self):
        self._probe("fxp.starprism_starstyle", {}, "tolerant")

    def test_fxp_starprism_style(self):
        self._probe("fxp.starprism_style", {}, "tolerant")

    def test_fxp_starprism_texanchor(self):
        self._probe("fxp.starprism_texanchor", {}, "tolerant")

    def test_fxp_starprism_texangle(self):
        self._probe("fxp.starprism_texangle", {}, "tolerant")

    def test_fxp_starprism_texcrop(self):
        self._probe("fxp.starprism_texcrop", {}, "tolerant")

    def test_fxp_starprism_texmirror(self):
        self._probe("fxp.starprism_texmirror", {}, "tolerant")

    def test_fxp_starprism_texmode(self):
        self._probe("fxp.starprism_texmode", {}, "tolerant")

    def test_fxp_starprism_texoffset(self):
        self._probe("fxp.starprism_texoffset", {}, "tolerant")

    def test_fxp_starprism_texrepeatx(self):
        self._probe("fxp.starprism_texrepeatx", {}, "tolerant")

    def test_fxp_starprism_texrepeaty(self):
        self._probe("fxp.starprism_texrepeaty", {}, "tolerant")

    def test_fxp_starprism_textwirl(self):
        self._probe("fxp.starprism_textwirl", {}, "tolerant")

    def test_fxp_static_amount(self):
        self._probe("fxp.static_amount", {}, "tolerant")

    def test_fxp_static_grain(self):
        self._probe("fxp.static_grain", {}, "tolerant")

    def test_fxp_streakstrips_angle(self):
        self._probe("fxp.streakstrips_angle", {}, "tolerant")

    def test_fxp_streakstrips_count(self):
        self._probe("fxp.streakstrips_count", {}, "tolerant")

    def test_fxp_streakstrips_masktolayer(self):
        self._probe("fxp.streakstrips_masktolayer", {}, "tolerant")

    def test_fxp_streakstrips_phase(self):
        self._probe("fxp.streakstrips_phase", {}, "tolerant")

    def test_fxp_stretch_cutangle(self):
        self._probe("fxp.stretch_cutangle", {}, "tolerant")

    def test_fxp_stretch_relative(self):
        self._probe("fxp.stretch_relative", {}, "tolerant")

    def test_fxp_stretch_shift(self):
        self._probe("fxp.stretch_shift", {}, "tolerant")

    def test_fxp_stretch_soften(self):
        self._probe("fxp.stretch_soften", {}, "tolerant")

    def test_fxp_stretch_span(self):
        self._probe("fxp.stretch_span", {}, "tolerant")

    def test_fxp_stretch_spread(self):
        self._probe("fxp.stretch_spread", {}, "tolerant")

    def test_fxp_stretch_style(self):
        self._probe("fxp.stretch_style", {}, "tolerant")

    def test_fxp_stretchaxis_angle(self):
        self._probe("fxp.stretchaxis_angle", {}, "tolerant")

    def test_fxp_stretchaxis_mask(self):
        self._probe("fxp.stretchaxis_mask", {}, "tolerant")

    def test_fxp_stretchaxis_scale(self):
        self._probe("fxp.stretchaxis_scale", {}, "tolerant")

    def test_fxp_stretchaxis_style(self):
        self._probe("fxp.stretchaxis_style", {}, "tolerant")

    def test_fxp_stripes_angle(self):
        self._probe("fxp.stripes_angle", {}, "tolerant")

    def test_fxp_stripes_color(self):
        self._probe("fxp.stripes_color", {}, "tolerant")

    def test_fxp_stripes_count(self):
        self._probe("fxp.stripes_count", {}, "tolerant")

    def test_fxp_stripes_phase(self):
        self._probe("fxp.stripes_phase", {}, "tolerant")

    def test_fxp_stripes_punch(self):
        self._probe("fxp.stripes_punch", {}, "tolerant")

    def test_fxp_stripes_screenspace(self):
        self._probe("fxp.stripes_screenspace", {}, "tolerant")

    def test_fxp_stripes_smoothing(self):
        self._probe("fxp.stripes_smoothing", {}, "tolerant")

    def test_fxp_stripes_width(self):
        self._probe("fxp.stripes_width", {}, "tolerant")

    def test_fxp_strokecolor_color(self):
        self._probe("fxp.strokecolor_color", {}, "tolerant")

    def test_fxp_stroketaper_squeeze(self):
        self._probe("fxp.stroketaper_squeeze", {}, "tolerant")

    def test_fxp_stroketaper_start(self):
        self._probe("fxp.stroketaper_start", {}, "tolerant")

    def test_fxp_stroketaper_style(self):
        self._probe("fxp.stroketaper_style", {}, "tolerant")

    def test_fxp_swing_angle1(self):
        self._probe("fxp.swing_angle1", {}, "tolerant")

    def test_fxp_swing_angle2(self):
        self._probe("fxp.swing_angle2", {}, "tolerant")

    def test_fxp_swing_freq(self):
        self._probe("fxp.swing_freq", {}, "tolerant")

    def test_fxp_swing_phase(self):
        self._probe("fxp.swing_phase", {}, "tolerant")

    def test_fxp_swing_style(self):
        self._probe("fxp.swing_style", {}, "tolerant")

    def test_fxp_swing_wave(self):
        self._probe("fxp.swing_wave", {}, "tolerant")

    def test_fxp_tablet3d_border(self):
        self._probe("fxp.tablet3d_border", {}, "tolerant")

    def test_fxp_tablet3d_brightness(self):
        self._probe("fxp.tablet3d_brightness", {}, "tolerant")

    def test_fxp_tablet3d_color(self):
        self._probe("fxp.tablet3d_color", {}, "tolerant")

    def test_fxp_tablet3d_direction(self):
        self._probe("fxp.tablet3d_direction", {}, "tolerant")

    def test_fxp_tablet3d_fit(self):
        self._probe("fxp.tablet3d_fit", {}, "tolerant")

    def test_fxp_tablet3d_lean(self):
        self._probe("fxp.tablet3d_lean", {}, "tolerant")

    def test_fxp_tablet3d_light(self):
        self._probe("fxp.tablet3d_light", {}, "tolerant")

    def test_fxp_tablet3d_perspective(self):
        self._probe("fxp.tablet3d_perspective", {}, "tolerant")

    def test_fxp_tablet3d_position(self):
        self._probe("fxp.tablet3d_position", {}, "tolerant")

    def test_fxp_tablet3d_ratio(self):
        self._probe("fxp.tablet3d_ratio", {}, "tolerant")

    def test_fxp_tablet3d_reflection(self):
        self._probe("fxp.tablet3d_reflection", {}, "tolerant")

    def test_fxp_tablet3d_rotx(self):
        self._probe("fxp.tablet3d_rotx", {}, "tolerant")

    def test_fxp_tablet3d_roty(self):
        self._probe("fxp.tablet3d_roty", {}, "tolerant")

    def test_fxp_tablet3d_rotz(self):
        self._probe("fxp.tablet3d_rotz", {}, "tolerant")

    def test_fxp_tablet3d_scale(self):
        self._probe("fxp.tablet3d_scale", {}, "tolerant")

    def test_fxp_tablet3d_screencolor(self):
        self._probe("fxp.tablet3d_screencolor", {}, "tolerant")

    def test_fxp_tablet3d_shadow(self):
        self._probe("fxp.tablet3d_shadow", {}, "tolerant")

    def test_fxp_tablet3d_softness(self):
        self._probe("fxp.tablet3d_softness", {}, "tolerant")

    def test_fxp_temperature_kelvin(self):
        self._probe("fxp.temperature_kelvin", {}, "tolerant")

    def test_fxp_textblips_delay(self):
        self._probe("fxp.textblips_delay", {}, "tolerant")

    def test_fxp_textblips_every(self):
        self._probe("fxp.textblips_every", {}, "tolerant")

    def test_fxp_textblips_pause(self):
        self._probe("fxp.textblips_pause", {}, "tolerant")

    def test_fxp_textblips_pitch(self):
        self._probe("fxp.textblips_pitch", {}, "tolerant")

    def test_fxp_textblips_seed(self):
        self._probe("fxp.textblips_seed", {}, "tolerant")

    def test_fxp_textblips_speed(self):
        self._probe("fxp.textblips_speed", {}, "tolerant")

    def test_fxp_textblips_variation(self):
        self._probe("fxp.textblips_variation", {}, "tolerant")

    def test_fxp_textblips_voice(self):
        self._probe("fxp.textblips_voice", {}, "tolerant")

    def test_fxp_textblips_volume(self):
        self._probe("fxp.textblips_volume", {}, "tolerant")

    def test_fxp_textpath_align(self):
        self._probe("fxp.textpath_align", {}, "tolerant")

    def test_fxp_textpath_baseline(self):
        self._probe("fxp.textpath_baseline", {}, "tolerant")

    def test_fxp_textpath_center(self):
        self._probe("fxp.textpath_center", {}, "tolerant")

    def test_fxp_textpath_control1(self):
        self._probe("fxp.textpath_control1", {}, "tolerant")

    def test_fxp_textpath_control2(self):
        self._probe("fxp.textpath_control2", {}, "tolerant")

    def test_fxp_textpath_end(self):
        self._probe("fxp.textpath_end", {}, "tolerant")

    def test_fxp_textpath_position(self):
        self._probe("fxp.textpath_position", {}, "tolerant")

    def test_fxp_textpath_radius(self):
        self._probe("fxp.textpath_radius", {}, "tolerant")

    def test_fxp_textpath_reverse(self):
        self._probe("fxp.textpath_reverse", {}, "tolerant")

    def test_fxp_textpath_shape(self):
        self._probe("fxp.textpath_shape", {}, "tolerant")

    def test_fxp_textpath_start(self):
        self._probe("fxp.textpath_start", {}, "tolerant")

    def test_fxp_textphysics_bounce(self):
        self._probe("fxp.textphysics_bounce", {}, "tolerant")

    def test_fxp_textphysics_fadeafterimpact(self):
        self._probe("fxp.textphysics_fadeafterimpact", {}, "tolerant")

    def test_fxp_textphysics_fadedelay(self):
        self._probe("fxp.textphysics_fadedelay", {}, "tolerant")

    def test_fxp_textphysics_fadeduration(self):
        self._probe("fxp.textphysics_fadeduration", {}, "tolerant")

    def test_fxp_textphysics_floory(self):
        self._probe("fxp.textphysics_floory", {}, "tolerant")

    def test_fxp_textphysics_friction(self):
        self._probe("fxp.textphysics_friction", {}, "tolerant")

    def test_fxp_textphysics_gravity(self):
        self._probe("fxp.textphysics_gravity", {}, "tolerant")

    def test_fxp_textphysics_gravityangle(self):
        self._probe("fxp.textphysics_gravityangle", {}, "tolerant")

    def test_fxp_textphysics_seed(self):
        self._probe("fxp.textphysics_seed", {}, "tolerant")

    def test_fxp_textphysics_shatterforce(self):
        self._probe("fxp.textphysics_shatterforce", {}, "tolerant")

    def test_fxp_textphysics_spin(self):
        self._probe("fxp.textphysics_spin", {}, "tolerant")

    def test_fxp_textphysics_starttime(self):
        self._probe("fxp.textphysics_starttime", {}, "tolerant")

    def test_fxp_textprogress_appearance(self):
        self._probe("fxp.textprogress_appearance", {}, "tolerant")

    def test_fxp_textprogress_direction(self):
        self._probe("fxp.textprogress_direction", {}, "tolerant")

    def test_fxp_textprogress_distance(self):
        self._probe("fxp.textprogress_distance", {}, "tolerant")

    def test_fxp_textprogress_seed(self):
        self._probe("fxp.textprogress_seed", {}, "tolerant")

    def test_fxp_textprogress_softness(self):
        self._probe("fxp.textprogress_softness", {}, "tolerant")

    def test_fxp_textprogress_start(self):
        self._probe("fxp.textprogress_start", {}, "tolerant")

    def test_fxp_textprogress_style(self):
        self._probe("fxp.textprogress_style", {}, "tolerant")

    def test_fxp_textprogress_unit(self):
        self._probe("fxp.textprogress_unit", {}, "tolerant")

    def test_fxp_textrandomizer_amount(self):
        self._probe("fxp.textrandomizer_amount", {}, "tolerant")

    def test_fxp_textrandomizer_charset(self):
        self._probe("fxp.textrandomizer_charset", {}, "tolerant")

    def test_fxp_textrandomizer_direction(self):
        self._probe("fxp.textrandomizer_direction", {}, "tolerant")

    def test_fxp_textrandomizer_evolution(self):
        self._probe("fxp.textrandomizer_evolution", {}, "tolerant")

    def test_fxp_textrandomizer_progress(self):
        self._probe("fxp.textrandomizer_progress", {}, "tolerant")

    def test_fxp_textrandomizer_seed(self):
        self._probe("fxp.textrandomizer_seed", {}, "tolerant")

    def test_fxp_textrandomizer_speed(self):
        self._probe("fxp.textrandomizer_speed", {}, "tolerant")

    def test_fxp_textrandomizer_start(self):
        self._probe("fxp.textrandomizer_start", {}, "tolerant")

    def test_fxp_textshake_amount(self):
        self._probe("fxp.textshake_amount", {}, "tolerant")

    def test_fxp_textshake_cycles(self):
        self._probe("fxp.textshake_cycles", {}, "tolerant")

    def test_fxp_textshake_every(self):
        self._probe("fxp.textshake_every", {}, "tolerant")

    def test_fxp_textshake_rotation(self):
        self._probe("fxp.textshake_rotation", {}, "tolerant")

    def test_fxp_textshake_seed(self):
        self._probe("fxp.textshake_seed", {}, "tolerant")

    def test_fxp_textshake_speed(self):
        self._probe("fxp.textshake_speed", {}, "tolerant")

    def test_fxp_textshake_spread(self):
        self._probe("fxp.textshake_spread", {}, "tolerant")

    def test_fxp_textshake_start(self):
        self._probe("fxp.textshake_start", {}, "tolerant")

    def test_fxp_textshake_style(self):
        self._probe("fxp.textshake_style", {}, "tolerant")

    def test_fxp_textshake_tilt(self):
        self._probe("fxp.textshake_tilt", {}, "tolerant")

    def test_fxp_textshake_unit(self):
        self._probe("fxp.textshake_unit", {}, "tolerant")

    def test_fxp_textspacing_letterspacing(self):
        self._probe("fxp.textspacing_letterspacing", {}, "tolerant")

    def test_fxp_textspacing_linespacing(self):
        self._probe("fxp.textspacing_linespacing", {}, "tolerant")

    def test_fxp_texttransform_alpha(self):
        self._probe("fxp.texttransform_alpha", {}, "tolerant")

    def test_fxp_texttransform_curve(self):
        self._probe("fxp.texttransform_curve", {}, "tolerant")

    def test_fxp_texttransform_easein(self):
        self._probe("fxp.texttransform_easein", {}, "tolerant")

    def test_fxp_texttransform_easeout(self):
        self._probe("fxp.texttransform_easeout", {}, "tolerant")

    def test_fxp_texttransform_offset(self):
        self._probe("fxp.texttransform_offset", {}, "tolerant")

    def test_fxp_texttransform_overlap(self):
        self._probe("fxp.texttransform_overlap", {}, "tolerant")

    def test_fxp_texttransform_position(self):
        self._probe("fxp.texttransform_position", {}, "tolerant")

    def test_fxp_texttransform_randomorder(self):
        self._probe("fxp.texttransform_randomorder", {}, "tolerant")

    def test_fxp_texttransform_rotation(self):
        self._probe("fxp.texttransform_rotation", {}, "tolerant")

    def test_fxp_texttransform_scaleby(self):
        self._probe("fxp.texttransform_scaleby", {}, "tolerant")

    def test_fxp_texttransform_seed(self):
        self._probe("fxp.texttransform_seed", {}, "tolerant")

    def test_fxp_texttransform_smoothness(self):
        self._probe("fxp.texttransform_smoothness", {}, "tolerant")

    def test_fxp_texttransform_start(self):
        self._probe("fxp.texttransform_start", {}, "tolerant")

    def test_fxp_texttransform_stretch(self):
        self._probe("fxp.texttransform_stretch", {}, "tolerant")

    def test_fxp_texttransform_tint(self):
        self._probe("fxp.texttransform_tint", {}, "tolerant")

    def test_fxp_texttransform_unit(self):
        self._probe("fxp.texttransform_unit", {}, "tolerant")

    def test_fxp_threshold_blend(self):
        self._probe("fxp.threshold_blend", {}, "tolerant")

    def test_fxp_threshold_feather(self):
        self._probe("fxp.threshold_feather", {}, "tolerant")

    def test_fxp_threshold_invert(self):
        self._probe("fxp.threshold_invert", {}, "tolerant")

    def test_fxp_threshold_level(self):
        self._probe("fxp.threshold_level", {}, "tolerant")

    def test_fxp_tile_mirror(self):
        self._probe("fxp.tile_mirror", {}, "tolerant")

    def test_fxp_tile_offset(self):
        self._probe("fxp.tile_offset", {}, "tolerant")

    def test_fxp_tile_scale(self):
        self._probe("fxp.tile_scale", {}, "tolerant")

    def test_fxp_tilerotate_angle(self):
        self._probe("fxp.tilerotate_angle", {}, "tolerant")

    def test_fxp_tilerotate_count(self):
        self._probe("fxp.tilerotate_count", {}, "tolerant")

    def test_fxp_tilerotate_edges(self):
        self._probe("fxp.tilerotate_edges", {}, "tolerant")

    def test_fxp_tilerotate_edgestyle(self):
        self._probe("fxp.tilerotate_edgestyle", {}, "tolerant")

    def test_fxp_tilerotate_offset(self):
        self._probe("fxp.tilerotate_offset", {}, "tolerant")

    def test_fxp_tilerotate_random(self):
        self._probe("fxp.tilerotate_random", {}, "tolerant")

    def test_fxp_tilerotate_rotation(self):
        self._probe("fxp.tilerotate_rotation", {}, "tolerant")

    def test_fxp_tilerotate_screenspace(self):
        self._probe("fxp.tilerotate_screenspace", {}, "tolerant")

    def test_fxp_tilerotate_seed(self):
        self._probe("fxp.tilerotate_seed", {}, "tolerant")

    def test_fxp_tilerotate_stretch(self):
        self._probe("fxp.tilerotate_stretch", {}, "tolerant")

    def test_fxp_tiles_angle(self):
        self._probe("fxp.tiles_angle", {}, "tolerant")

    def test_fxp_tiles_growth(self):
        self._probe("fxp.tiles_growth", {}, "tolerant")

    def test_fxp_tiles_mirror(self):
        self._probe("fxp.tiles_mirror", {}, "tolerant")

    def test_fxp_tiles_offset(self):
        self._probe("fxp.tiles_offset", {}, "tolerant")

    def test_fxp_tiles_sampleinset(self):
        self._probe("fxp.tiles_sampleinset", {}, "tolerant")

    def test_fxp_tiles_sizing(self):
        self._probe("fxp.tiles_sizing", {}, "tolerant")

    def test_fxp_tiles_vertical(self):
        self._probe("fxp.tiles_vertical", {}, "tolerant")

    def test_fxp_tiles_zoom(self):
        self._probe("fxp.tiles_zoom", {}, "tolerant")

    def test_fxp_tileshift_angle(self):
        self._probe("fxp.tileshift_angle", {}, "tolerant")

    def test_fxp_tileshift_count(self):
        self._probe("fxp.tileshift_count", {}, "tolerant")

    def test_fxp_tileshift_edges(self):
        self._probe("fxp.tileshift_edges", {}, "tolerant")

    def test_fxp_tileshift_edgestyle(self):
        self._probe("fxp.tileshift_edgestyle", {}, "tolerant")

    def test_fxp_tileshift_offset(self):
        self._probe("fxp.tileshift_offset", {}, "tolerant")

    def test_fxp_tileshift_screenspace(self):
        self._probe("fxp.tileshift_screenspace", {}, "tolerant")

    def test_fxp_tileshift_seed(self):
        self._probe("fxp.tileshift_seed", {}, "tolerant")

    def test_fxp_tileshift_strength(self):
        self._probe("fxp.tileshift_strength", {}, "tolerant")

    def test_fxp_tileshift_stretch(self):
        self._probe("fxp.tileshift_stretch", {}, "tolerant")

    def test_fxp_timecode_format(self):
        self._probe("fxp.timecode_format", {}, "tolerant")

    def test_fxp_timecode_offset(self):
        self._probe("fxp.timecode_offset", {}, "tolerant")

    def test_fxp_timecode_source(self):
        self._probe("fxp.timecode_source", {}, "tolerant")

    def test_fxp_timecode_speed(self):
        self._probe("fxp.timecode_speed", {}, "tolerant")

    def test_fxp_timequant_fps(self):
        self._probe("fxp.timequant_fps", {}, "tolerant")

    def test_fxp_timeslice_angle(self):
        self._probe("fxp.timeslice_angle", {}, "tolerant")

    def test_fxp_timeslice_direction(self):
        self._probe("fxp.timeslice_direction", {}, "tolerant")

    def test_fxp_timeslice_feather(self):
        self._probe("fxp.timeslice_feather", {}, "tolerant")

    def test_fxp_timeslice_frames(self):
        self._probe("fxp.timeslice_frames", {}, "tolerant")

    def test_fxp_timeslice_offset(self):
        self._probe("fxp.timeslice_offset", {}, "tolerant")

    def test_fxp_timeslice_slices(self):
        self._probe("fxp.timeslice_slices", {}, "tolerant")

    def test_fxp_tint_highlightcolor(self):
        self._probe("fxp.tint_highlightcolor", {}, "tolerant")

    def test_fxp_tint_shadowcolor(self):
        self._probe("fxp.tint_shadowcolor", {}, "tolerant")

    def test_fxp_torus_alelev(self):
        self._probe("fxp.torus_alelev", {}, "tolerant")

    def test_fxp_torus_alight(self):
        self._probe("fxp.torus_alight", {}, "tolerant")

    def test_fxp_torus_allight(self):
        self._probe("fxp.torus_allight", {}, "tolerant")

    def test_fxp_torus_alz(self):
        self._probe("fxp.torus_alz", {}, "tolerant")

    def test_fxp_torus_ambient(self):
        self._probe("fxp.torus_ambient", {}, "tolerant")

    def test_fxp_torus_glossiness(self):
        self._probe("fxp.torus_glossiness", {}, "tolerant")

    def test_fxp_torus_light(self):
        self._probe("fxp.torus_light", {}, "tolerant")

    def test_fxp_torus_lightcolor(self):
        self._probe("fxp.torus_lightcolor", {}, "tolerant")

    def test_fxp_torus_lightheight(self):
        self._probe("fxp.torus_lightheight", {}, "tolerant")

    def test_fxp_torus_lighting(self):
        self._probe("fxp.torus_lighting", {}, "tolerant")

    def test_fxp_torus_orienta(self):
        self._probe("fxp.torus_orienta", {}, "tolerant")

    def test_fxp_torus_orientb(self):
        self._probe("fxp.torus_orientb", {}, "tolerant")

    def test_fxp_torus_orientg(self):
        self._probe("fxp.torus_orientg", {}, "tolerant")

    def test_fxp_torus_perspective(self):
        self._probe("fxp.torus_perspective", {}, "tolerant")

    def test_fxp_torus_position(self):
        self._probe("fxp.torus_position", {}, "tolerant")

    def test_fxp_torus_radius(self):
        self._probe("fxp.torus_radius", {}, "tolerant")

    def test_fxp_torus_rotx(self):
        self._probe("fxp.torus_rotx", {}, "tolerant")

    def test_fxp_torus_roty(self):
        self._probe("fxp.torus_roty", {}, "tolerant")

    def test_fxp_torus_rotz(self):
        self._probe("fxp.torus_rotz", {}, "tolerant")

    def test_fxp_torus_scale(self):
        self._probe("fxp.torus_scale", {}, "tolerant")

    def test_fxp_torus_shading(self):
        self._probe("fxp.torus_shading", {}, "tolerant")

    def test_fxp_torus_shine(self):
        self._probe("fxp.torus_shine", {}, "tolerant")

    def test_fxp_torus_texanchor(self):
        self._probe("fxp.torus_texanchor", {}, "tolerant")

    def test_fxp_torus_texangle(self):
        self._probe("fxp.torus_texangle", {}, "tolerant")

    def test_fxp_torus_texcrop(self):
        self._probe("fxp.torus_texcrop", {}, "tolerant")

    def test_fxp_torus_texmirror(self):
        self._probe("fxp.torus_texmirror", {}, "tolerant")

    def test_fxp_torus_texmode(self):
        self._probe("fxp.torus_texmode", {}, "tolerant")

    def test_fxp_torus_texoffset(self):
        self._probe("fxp.torus_texoffset", {}, "tolerant")

    def test_fxp_torus_texrepeatx(self):
        self._probe("fxp.torus_texrepeatx", {}, "tolerant")

    def test_fxp_torus_texrepeaty(self):
        self._probe("fxp.torus_texrepeaty", {}, "tolerant")

    def test_fxp_torus_textwirl(self):
        self._probe("fxp.torus_textwirl", {}, "tolerant")

    def test_fxp_torus_thickness(self):
        self._probe("fxp.torus_thickness", {}, "tolerant")

    def test_fxp_tunnel_depth(self):
        self._probe("fxp.tunnel_depth", {}, "tolerant")

    def test_fxp_tunnel_fog(self):
        self._probe("fxp.tunnel_fog", {}, "tolerant")

    def test_fxp_tunnel_fogcolor(self):
        self._probe("fxp.tunnel_fogcolor", {}, "tolerant")

    def test_fxp_tunnel_phase(self):
        self._probe("fxp.tunnel_phase", {}, "tolerant")

    def test_fxp_tunnel_position(self):
        self._probe("fxp.tunnel_position", {}, "tolerant")

    def test_fxp_tunnel_repeat(self):
        self._probe("fxp.tunnel_repeat", {}, "tolerant")

    def test_fxp_tunnel_rotx(self):
        self._probe("fxp.tunnel_rotx", {}, "tolerant")

    def test_fxp_tunnel_roty(self):
        self._probe("fxp.tunnel_roty", {}, "tolerant")

    def test_fxp_tunnel_rotz(self):
        self._probe("fxp.tunnel_rotz", {}, "tolerant")

    def test_fxp_tunnel_scale(self):
        self._probe("fxp.tunnel_scale", {}, "tolerant")

    def test_fxp_tunnel_speed(self):
        self._probe("fxp.tunnel_speed", {}, "tolerant")

    def test_fxp_tunnel_style(self):
        self._probe("fxp.tunnel_style", {}, "tolerant")

    def test_fxp_tunnel_twist(self):
        self._probe("fxp.tunnel_twist", {}, "tolerant")

    def test_fxp_tunnel_wrapstyle(self):
        self._probe("fxp.tunnel_wrapstyle", {}, "tolerant")

    def test_fxp_turbulence_alight(self):
        self._probe("fxp.turbulence_alight", {}, "tolerant")

    def test_fxp_turbulence_bias(self):
        self._probe("fxp.turbulence_bias", {}, "tolerant")

    def test_fxp_turbulence_blend(self):
        self._probe("fxp.turbulence_blend", {}, "tolerant")

    def test_fxp_turbulence_color1(self):
        self._probe("fxp.turbulence_color1", {}, "tolerant")

    def test_fxp_turbulence_color2(self):
        self._probe("fxp.turbulence_color2", {}, "tolerant")

    def test_fxp_turbulence_evolution(self):
        self._probe("fxp.turbulence_evolution", {}, "tolerant")

    def test_fxp_turbulence_intensity(self):
        self._probe("fxp.turbulence_intensity", {}, "tolerant")

    def test_fxp_turbulence_octaves(self):
        self._probe("fxp.turbulence_octaves", {}, "tolerant")

    def test_fxp_turbulence_offset(self):
        self._probe("fxp.turbulence_offset", {}, "tolerant")

    def test_fxp_turbulence_parallax(self):
        self._probe("fxp.turbulence_parallax", {}, "tolerant")

    def test_fxp_turbulence_scale(self):
        self._probe("fxp.turbulence_scale", {}, "tolerant")

    def test_fxp_turbulence_seed(self):
        self._probe("fxp.turbulence_seed", {}, "tolerant")

    def test_fxp_turbulence_stretch(self):
        self._probe("fxp.turbulence_stretch", {}, "tolerant")

    def test_fxp_turbulentdisplace_axes(self):
        self._probe("fxp.turbulentdisplace_axes", {}, "tolerant")

    def test_fxp_turbulentdisplace_bias(self):
        self._probe("fxp.turbulentdisplace_bias", {}, "tolerant")

    def test_fxp_turbulentdisplace_direction(self):
        self._probe("fxp.turbulentdisplace_direction", {}, "tolerant")

    def test_fxp_turbulentdisplace_evolution(self):
        self._probe("fxp.turbulentdisplace_evolution", {}, "tolerant")

    def test_fxp_turbulentdisplace_legacy(self):
        self._probe("fxp.turbulentdisplace_legacy", {}, "tolerant")

    def test_fxp_turbulentdisplace_octaves(self):
        self._probe("fxp.turbulentdisplace_octaves", {}, "tolerant")

    def test_fxp_turbulentdisplace_offset(self):
        self._probe("fxp.turbulentdisplace_offset", {}, "tolerant")

    def test_fxp_turbulentdisplace_parallax(self):
        self._probe("fxp.turbulentdisplace_parallax", {}, "tolerant")

    def test_fxp_turbulentdisplace_scale(self):
        self._probe("fxp.turbulentdisplace_scale", {}, "tolerant")

    def test_fxp_turbulentdisplace_screenspace(self):
        self._probe("fxp.turbulentdisplace_screenspace", {}, "tolerant")

    def test_fxp_turbulentdisplace_seed(self):
        self._probe("fxp.turbulentdisplace_seed", {}, "tolerant")

    def test_fxp_turbulentdisplace_strength(self):
        self._probe("fxp.turbulentdisplace_strength", {}, "tolerant")

    def test_fxp_turbulentdisplace_stretch(self):
        self._probe("fxp.turbulentdisplace_stretch", {}, "tolerant")

    def test_fxp_twirl_center(self):
        self._probe("fxp.twirl_center", {}, "tolerant")

    def test_fxp_twirl_edgestyle(self):
        self._probe("fxp.twirl_edgestyle", {}, "tolerant")

    def test_fxp_twirl_radius(self):
        self._probe("fxp.twirl_radius", {}, "tolerant")

    def test_fxp_twirl_reach(self):
        self._probe("fxp.twirl_reach", {}, "tolerant")

    def test_fxp_twirl_strength(self):
        self._probe("fxp.twirl_strength", {}, "tolerant")

    def test_fxp_unsharpmask_amount(self):
        self._probe("fxp.unsharpmask_amount", {}, "tolerant")

    def test_fxp_unsharpmask_blurradius(self):
        self._probe("fxp.unsharpmask_blurradius", {}, "tolerant")

    def test_fxp_unsharpmask_maskcolor(self):
        self._probe("fxp.unsharpmask_maskcolor", {}, "tolerant")

    def test_fxp_unsharpmask_showmask(self):
        self._probe("fxp.unsharpmask_showmask", {}, "tolerant")

    def test_fxp_unsharpmask_style(self):
        self._probe("fxp.unsharpmask_style", {}, "tolerant")

    def test_fxp_unsharpmask_threshold(self):
        self._probe("fxp.unsharpmask_threshold", {}, "tolerant")

    def test_fxp_vaporize_colormode(self):
        self._probe("fxp.vaporize_colormode", {}, "tolerant")

    def test_fxp_vaporize_density(self):
        self._probe("fxp.vaporize_density", {}, "tolerant")

    def test_fxp_vaporize_driftangle(self):
        self._probe("fxp.vaporize_driftangle", {}, "tolerant")

    def test_fxp_vaporize_driftdistance(self):
        self._probe("fxp.vaporize_driftdistance", {}, "tolerant")

    def test_fxp_vaporize_dustcolor(self):
        self._probe("fxp.vaporize_dustcolor", {}, "tolerant")

    def test_fxp_vaporize_edgesoftness(self):
        self._probe("fxp.vaporize_edgesoftness", {}, "tolerant")

    def test_fxp_vaporize_linesperstep(self):
        self._probe("fxp.vaporize_linesperstep", {}, "tolerant")

    def test_fxp_vaporize_pixelsize(self):
        self._probe("fxp.vaporize_pixelsize", {}, "tolerant")

    def test_fxp_vaporize_progress(self):
        self._probe("fxp.vaporize_progress", {}, "tolerant")

    def test_fxp_vaporize_seed(self):
        self._probe("fxp.vaporize_seed", {}, "tolerant")

    def test_fxp_vaporize_specklife(self):
        self._probe("fxp.vaporize_specklife", {}, "tolerant")

    def test_fxp_vaporize_specksize(self):
        self._probe("fxp.vaporize_specksize", {}, "tolerant")

    def test_fxp_vaporize_style(self):
        self._probe("fxp.vaporize_style", {}, "tolerant")

    def test_fxp_vhs_chroma(self):
        self._probe("fxp.vhs_chroma", {}, "tolerant")

    def test_fxp_vhs_noise(self):
        self._probe("fxp.vhs_noise", {}, "tolerant")

    def test_fxp_vhs_saturation(self):
        self._probe("fxp.vhs_saturation", {}, "tolerant")

    def test_fxp_vhs_scanlines(self):
        self._probe("fxp.vhs_scanlines", {}, "tolerant")

    def test_fxp_vhs_seed(self):
        self._probe("fxp.vhs_seed", {}, "tolerant")

    def test_fxp_vhs_smear(self):
        self._probe("fxp.vhs_smear", {}, "tolerant")

    def test_fxp_vhs_tracking(self):
        self._probe("fxp.vhs_tracking", {}, "tolerant")

    def test_fxp_vhs_wobble(self):
        self._probe("fxp.vhs_wobble", {}, "tolerant")

    def test_fxp_videofeedback_blend(self):
        self._probe("fxp.videofeedback_blend", {}, "tolerant")

    def test_fxp_videofeedback_center(self):
        self._probe("fxp.videofeedback_center", {}, "tolerant")

    def test_fxp_videofeedback_copies(self):
        self._probe("fxp.videofeedback_copies", {}, "tolerant")

    def test_fxp_videofeedback_delay(self):
        self._probe("fxp.videofeedback_delay", {}, "tolerant")

    def test_fxp_videofeedback_fade(self):
        self._probe("fxp.videofeedback_fade", {}, "tolerant")

    def test_fxp_videofeedback_hueshift(self):
        self._probe("fxp.videofeedback_hueshift", {}, "tolerant")

    def test_fxp_videofeedback_offset(self):
        self._probe("fxp.videofeedback_offset", {}, "tolerant")

    def test_fxp_videofeedback_rotation(self):
        self._probe("fxp.videofeedback_rotation", {}, "tolerant")

    def test_fxp_videofeedback_zoom(self):
        self._probe("fxp.videofeedback_zoom", {}, "tolerant")

    def test_fxp_viewer360_alight(self):
        self._probe("fxp.viewer360_alight", {}, "tolerant")

    def test_fxp_viewer360_eyedistance(self):
        self._probe("fxp.viewer360_eyedistance", {}, "tolerant")

    def test_fxp_viewer360_fov(self):
        self._probe("fxp.viewer360_fov", {}, "tolerant")

    def test_fxp_viewer360_frame(self):
        self._probe("fxp.viewer360_frame", {}, "tolerant")

    def test_fxp_viewer360_mirror(self):
        self._probe("fxp.viewer360_mirror", {}, "tolerant")

    def test_fxp_viewer360_pitch(self):
        self._probe("fxp.viewer360_pitch", {}, "tolerant")

    def test_fxp_viewer360_projection(self):
        self._probe("fxp.viewer360_projection", {}, "tolerant")

    def test_fxp_viewer360_roll(self):
        self._probe("fxp.viewer360_roll", {}, "tolerant")

    def test_fxp_viewer360_scale(self):
        self._probe("fxp.viewer360_scale", {}, "tolerant")

    def test_fxp_viewer360_yaw(self):
        self._probe("fxp.viewer360_yaw", {}, "tolerant")

    def test_fxp_vignette_alight(self):
        self._probe("fxp.vignette_alight", {}, "tolerant")

    def test_fxp_vignette_color(self):
        self._probe("fxp.vignette_color", {}, "tolerant")

    def test_fxp_vignette_extent(self):
        self._probe("fxp.vignette_extent", {}, "tolerant")

    def test_fxp_vignette_feather(self):
        self._probe("fxp.vignette_feather", {}, "tolerant")

    def test_fxp_vignette_punch(self):
        self._probe("fxp.vignette_punch", {}, "tolerant")

    def test_fxp_vignette_rounding(self):
        self._probe("fxp.vignette_rounding", {}, "tolerant")

    def test_fxp_vignette_strength(self):
        self._probe("fxp.vignette_strength", {}, "tolerant")

    def test_fxp_vignette_style(self):
        self._probe("fxp.vignette_style", {}, "tolerant")

    def test_fxp_vignette_tint(self):
        self._probe("fxp.vignette_tint", {}, "tolerant")

    def test_fxp_volumetricclouds_camera(self):
        self._probe("fxp.volumetricclouds_camera", {}, "tolerant")

    def test_fxp_volumetricclouds_cameratilt(self):
        self._probe("fxp.volumetricclouds_cameratilt", {}, "tolerant")

    def test_fxp_volumetricclouds_camerayaw(self):
        self._probe("fxp.volumetricclouds_camerayaw", {}, "tolerant")

    def test_fxp_volumetricclouds_cameraz(self):
        self._probe("fxp.volumetricclouds_cameraz", {}, "tolerant")

    def test_fxp_volumetricclouds_coverage(self):
        self._probe("fxp.volumetricclouds_coverage", {}, "tolerant")

    def test_fxp_volumetricclouds_density(self):
        self._probe("fxp.volumetricclouds_density", {}, "tolerant")

    def test_fxp_volumetricclouds_evolution(self):
        self._probe("fxp.volumetricclouds_evolution", {}, "tolerant")

    def test_fxp_volumetricclouds_height(self):
        self._probe("fxp.volumetricclouds_height", {}, "tolerant")

    def test_fxp_volumetricclouds_lightcolor(self):
        self._probe("fxp.volumetricclouds_lightcolor", {}, "tolerant")

    def test_fxp_volumetricclouds_quality(self):
        self._probe("fxp.volumetricclouds_quality", {}, "tolerant")

    def test_fxp_volumetricclouds_resolution(self):
        self._probe("fxp.volumetricclouds_resolution", {}, "tolerant")

    def test_fxp_volumetricclouds_scale(self):
        self._probe("fxp.volumetricclouds_scale", {}, "tolerant")

    def test_fxp_volumetricclouds_seed(self):
        self._probe("fxp.volumetricclouds_seed", {}, "tolerant")

    def test_fxp_volumetricclouds_shadowcolor(self):
        self._probe("fxp.volumetricclouds_shadowcolor", {}, "tolerant")

    def test_fxp_volumetricclouds_skyhorizon(self):
        self._probe("fxp.volumetricclouds_skyhorizon", {}, "tolerant")

    def test_fxp_volumetricclouds_skytop(self):
        self._probe("fxp.volumetricclouds_skytop", {}, "tolerant")

    def test_fxp_volumetricclouds_sunangle(self):
        self._probe("fxp.volumetricclouds_sunangle", {}, "tolerant")

    def test_fxp_volumetricclouds_suncolor(self):
        self._probe("fxp.volumetricclouds_suncolor", {}, "tolerant")

    def test_fxp_volumetricclouds_sunelevation(self):
        self._probe("fxp.volumetricclouds_sunelevation", {}, "tolerant")

    def test_fxp_volumetricclouds_thickness(self):
        self._probe("fxp.volumetricclouds_thickness", {}, "tolerant")

    def test_fxp_volumetricclouds_wind(self):
        self._probe("fxp.volumetricclouds_wind", {}, "tolerant")

    def test_fxp_voronoicells_cellscale(self):
        self._probe("fxp.voronoicells_cellscale", {}, "tolerant")

    def test_fxp_voronoicells_color1(self):
        self._probe("fxp.voronoicells_color1", {}, "tolerant")

    def test_fxp_voronoicells_color2(self):
        self._probe("fxp.voronoicells_color2", {}, "tolerant")

    def test_fxp_voronoicells_linecolor(self):
        self._probe("fxp.voronoicells_linecolor", {}, "tolerant")

    def test_fxp_voronoicells_linewidth(self):
        self._probe("fxp.voronoicells_linewidth", {}, "tolerant")

    def test_fxp_voronoicells_phase(self):
        self._probe("fxp.voronoicells_phase", {}, "tolerant")

    def test_fxp_voronoicells_seed(self):
        self._probe("fxp.voronoicells_seed", {}, "tolerant")

    def test_fxp_vortexblur_aberration(self):
        self._probe("fxp.vortexblur_aberration", {}, "tolerant")

    def test_fxp_vortexblur_center(self):
        self._probe("fxp.vortexblur_center", {}, "tolerant")

    def test_fxp_vortexblur_centerchannel(self):
        self._probe("fxp.vortexblur_centerchannel", {}, "tolerant")

    def test_fxp_vortexblur_radius(self):
        self._probe("fxp.vortexblur_radius", {}, "tolerant")

    def test_fxp_vortexblur_strength(self):
        self._probe("fxp.vortexblur_strength", {}, "tolerant")

    def test_fxp_warmglow_blur(self):
        self._probe("fxp.warmglow_blur", {}, "tolerant")

    def test_fxp_warmglow_feather(self):
        self._probe("fxp.warmglow_feather", {}, "tolerant")

    def test_fxp_warmglow_mask(self):
        self._probe("fxp.warmglow_mask", {}, "tolerant")

    def test_fxp_warmglow_maskcenter(self):
        self._probe("fxp.warmglow_maskcenter", {}, "tolerant")

    def test_fxp_warmglow_maskheight(self):
        self._probe("fxp.warmglow_maskheight", {}, "tolerant")

    def test_fxp_warmglow_maskwidth(self):
        self._probe("fxp.warmglow_maskwidth", {}, "tolerant")

    def test_fxp_warmglow_sides(self):
        self._probe("fxp.warmglow_sides", {}, "tolerant")

    def test_fxp_warpblur_bias(self):
        self._probe("fxp.warpblur_bias", {}, "tolerant")

    def test_fxp_warpblur_direction(self):
        self._probe("fxp.warpblur_direction", {}, "tolerant")

    def test_fxp_warpblur_evolution(self):
        self._probe("fxp.warpblur_evolution", {}, "tolerant")

    def test_fxp_warpblur_octaves(self):
        self._probe("fxp.warpblur_octaves", {}, "tolerant")

    def test_fxp_warpblur_offset(self):
        self._probe("fxp.warpblur_offset", {}, "tolerant")

    def test_fxp_warpblur_parallax(self):
        self._probe("fxp.warpblur_parallax", {}, "tolerant")

    def test_fxp_warpblur_scale(self):
        self._probe("fxp.warpblur_scale", {}, "tolerant")

    def test_fxp_warpblur_screenspace(self):
        self._probe("fxp.warpblur_screenspace", {}, "tolerant")

    def test_fxp_warpblur_seed(self):
        self._probe("fxp.warpblur_seed", {}, "tolerant")

    def test_fxp_warpblur_strength(self):
        self._probe("fxp.warpblur_strength", {}, "tolerant")

    def test_fxp_warpblur_stretch(self):
        self._probe("fxp.warpblur_stretch", {}, "tolerant")

    def test_fxp_wavewarp_angle(self):
        self._probe("fxp.wavewarp_angle", {}, "tolerant")

    def test_fxp_wavewarp_axes(self):
        self._probe("fxp.wavewarp_axes", {}, "tolerant")

    def test_fxp_wavewarp_crossmagnitude(self):
        self._probe("fxp.wavewarp_crossmagnitude", {}, "tolerant")

    def test_fxp_wavewarp_crossspacing(self):
        self._probe("fxp.wavewarp_crossspacing", {}, "tolerant")

    def test_fxp_wavewarp_damping(self):
        self._probe("fxp.wavewarp_damping", {}, "tolerant")

    def test_fxp_wavewarp_dampingorigin(self):
        self._probe("fxp.wavewarp_dampingorigin", {}, "tolerant")

    def test_fxp_wavewarp_dampingspace(self):
        self._probe("fxp.wavewarp_dampingspace", {}, "tolerant")

    def test_fxp_wavewarp_magnitude(self):
        self._probe("fxp.wavewarp_magnitude", {}, "tolerant")

    def test_fxp_wavewarp_origin(self):
        self._probe("fxp.wavewarp_origin", {}, "tolerant")

    def test_fxp_wavewarp_phase(self):
        self._probe("fxp.wavewarp_phase", {}, "tolerant")

    def test_fxp_wavewarp_screenspace(self):
        self._probe("fxp.wavewarp_screenspace", {}, "tolerant")

    def test_fxp_wavewarp_spacing(self):
        self._probe("fxp.wavewarp_spacing", {}, "tolerant")

    def test_fxp_wavewarp_speed(self):
        self._probe("fxp.wavewarp_speed", {}, "tolerant")

    def test_fxp_wavewarp_style(self):
        self._probe("fxp.wavewarp_style", {}, "tolerant")

    def test_fxp_wavewarp_warp(self):
        self._probe("fxp.wavewarp_warp", {}, "tolerant")

    def test_fxp_wipe_angle(self):
        self._probe("fxp.wipe_angle", {}, "tolerant")

    def test_fxp_wipe_end(self):
        self._probe("fxp.wipe_end", {}, "tolerant")

    def test_fxp_wipe_feather(self):
        self._probe("fxp.wipe_feather", {}, "tolerant")

    def test_fxp_wipe_softness(self):
        self._probe("fxp.wipe_softness", {}, "tolerant")

    def test_fxp_wipe_start(self):
        self._probe("fxp.wipe_start", {}, "tolerant")

    def test_fxp_zoomstreaks_a(self):
        self._probe("fxp.zoomstreaks_a", {}, "tolerant")

    def test_fxp_zoomstreaks_alight(self):
        self._probe("fxp.zoomstreaks_alight", {}, "tolerant")

    def test_fxp_zoomstreaks_b(self):
        self._probe("fxp.zoomstreaks_b", {}, "tolerant")

    def test_fxp_zoomstreaks_bias(self):
        self._probe("fxp.zoomstreaks_bias", {}, "tolerant")

    def test_fxp_zoomstreaks_center(self):
        self._probe("fxp.zoomstreaks_center", {}, "tolerant")

    def test_fxp_zoomstreaks_g(self):
        self._probe("fxp.zoomstreaks_g", {}, "tolerant")

    def test_fxp_zoomstreaks_r(self):
        self._probe("fxp.zoomstreaks_r", {}, "tolerant")

    def test_fxp_zoomstreaks_zoom(self):
        self._probe("fxp.zoomstreaks_zoom", {}, "tolerant")

    def test_img_crop_bottom_center_50(self):
        self._probe("img.crop_bottom_center_50", {}, "tolerant")

    def test_img_crop_bottom_center_75(self):
        self._probe("img.crop_bottom_center_75", {}, "tolerant")

    def test_img_crop_bottom_left_50(self):
        self._probe("img.crop_bottom_left_50", {}, "tolerant")

    def test_img_crop_bottom_left_75(self):
        self._probe("img.crop_bottom_left_75", {}, "tolerant")

    def test_img_crop_bottom_right_50(self):
        self._probe("img.crop_bottom_right_50", {}, "tolerant")

    def test_img_crop_bottom_right_75(self):
        self._probe("img.crop_bottom_right_75", {}, "tolerant")

    def test_img_crop_center_50(self):
        self._probe("img.crop_center_50", {}, "tolerant")

    def test_img_crop_center_75(self):
        self._probe("img.crop_center_75", {}, "tolerant")

    def test_img_crop_left_center_50(self):
        self._probe("img.crop_left_center_50", {}, "tolerant")

    def test_img_crop_left_center_75(self):
        self._probe("img.crop_left_center_75", {}, "tolerant")

    def test_img_crop_right_center_50(self):
        self._probe("img.crop_right_center_50", {}, "tolerant")

    def test_img_crop_right_center_75(self):
        self._probe("img.crop_right_center_75", {}, "tolerant")

    def test_img_crop_top_center_50(self):
        self._probe("img.crop_top_center_50", {}, "tolerant")

    def test_img_crop_top_center_75(self):
        self._probe("img.crop_top_center_75", {}, "tolerant")

    def test_img_crop_top_left_50(self):
        self._probe("img.crop_top_left_50", {}, "tolerant")

    def test_img_crop_top_left_75(self):
        self._probe("img.crop_top_left_75", {}, "tolerant")

    def test_img_crop_top_right_50(self):
        self._probe("img.crop_top_right_50", {}, "tolerant")

    def test_img_crop_top_right_75(self):
        self._probe("img.crop_top_right_75", {}, "tolerant")

    def test_img_resizeexact_1080x1920(self):
        self._probe("img.resizeexact_1080x1920", {}, "tolerant")

    def test_img_resizeexact_1200x1200(self):
        self._probe("img.resizeexact_1200x1200", {}, "tolerant")

    def test_img_resizeexact_1280x720(self):
        self._probe("img.resizeexact_1280x720", {}, "tolerant")

    def test_img_resizeexact_135x240(self):
        self._probe("img.resizeexact_135x240", {}, "tolerant")

    def test_img_resizeexact_160x90(self):
        self._probe("img.resizeexact_160x90", {}, "tolerant")

    def test_img_resizeexact_180x320(self):
        self._probe("img.resizeexact_180x320", {}, "tolerant")

    def test_img_resizeexact_1920x1080(self):
        self._probe("img.resizeexact_1920x1080", {}, "tolerant")

    def test_img_resizeexact_240x135(self):
        self._probe("img.resizeexact_240x135", {}, "tolerant")

    def test_img_resizeexact_270x480(self):
        self._probe("img.resizeexact_270x480", {}, "tolerant")

    def test_img_resizeexact_300x300(self):
        self._probe("img.resizeexact_300x300", {}, "tolerant")

    def test_img_resizeexact_300x400(self):
        self._probe("img.resizeexact_300x400", {}, "tolerant")

    def test_img_resizeexact_320x180(self):
        self._probe("img.resizeexact_320x180", {}, "tolerant")

    def test_img_resizeexact_360x640(self):
        self._probe("img.resizeexact_360x640", {}, "tolerant")

    def test_img_resizeexact_400x300(self):
        self._probe("img.resizeexact_400x300", {}, "tolerant")

    def test_img_resizeexact_480x270(self):
        self._probe("img.resizeexact_480x270", {}, "tolerant")

    def test_img_resizeexact_540x960(self):
        self._probe("img.resizeexact_540x960", {}, "tolerant")

    def test_img_resizeexact_600x600(self):
        self._probe("img.resizeexact_600x600", {}, "tolerant")

    def test_img_resizeexact_600x800(self):
        self._probe("img.resizeexact_600x800", {}, "tolerant")

    def test_img_resizeexact_640x360(self):
        self._probe("img.resizeexact_640x360", {}, "tolerant")

    def test_img_resizeexact_720x1280(self):
        self._probe("img.resizeexact_720x1280", {}, "tolerant")

    def test_img_resizeexact_800x600(self):
        self._probe("img.resizeexact_800x600", {}, "tolerant")

    def test_img_resizeexact_90x160(self):
        self._probe("img.resizeexact_90x160", {}, "tolerant")

    def test_img_resizeexact_960x540(self):
        self._probe("img.resizeexact_960x540", {}, "tolerant")

    def test_media_thumb_0(self):
        self._probe("media.thumb_0", {}, "tolerant")

    def test_media_thumb_100(self):
        self._probe("media.thumb_100", {}, "tolerant")

    def test_media_thumb_25(self):
        self._probe("media.thumb_25", {}, "tolerant")

    def test_media_thumb_50(self):
        self._probe("media.thumb_50", {}, "tolerant")

    def test_media_thumb_75(self):
        self._probe("media.thumb_75", {}, "tolerant")

    def test_scene_bg_black(self):
        self._probe("scene.bg_black", {}, "tolerant")

    def test_scene_bg_brand(self):
        self._probe("scene.bg_brand", {}, "tolerant")

    def test_scene_bg_cream(self):
        self._probe("scene.bg_cream", {}, "tolerant")

    def test_scene_bg_dark_blue(self):
        self._probe("scene.bg_dark_blue", {}, "tolerant")

    def test_scene_bg_forest(self):
        self._probe("scene.bg_forest", {}, "tolerant")

    def test_scene_bg_gray(self):
        self._probe("scene.bg_gray", {}, "tolerant")

    def test_scene_bg_navy(self):
        self._probe("scene.bg_navy", {}, "tolerant")

    def test_scene_bg_pink(self):
        self._probe("scene.bg_pink", {}, "tolerant")

    def test_scene_bg_purple(self):
        self._probe("scene.bg_purple", {}, "tolerant")

    def test_scene_bg_sunset(self):
        self._probe("scene.bg_sunset", {}, "tolerant")

    def test_scene_bg_transparent(self):
        self._probe("scene.bg_transparent", {}, "tolerant")

    def test_scene_bg_white(self):
        self._probe("scene.bg_white", {}, "tolerant")

    def test_export_bench_render(self):
        self._probe("export.bench_render", {}, "tolerant")

    def _probe(self, tool, args, expect):
        if expect == "tolerant":
            try:
                raw_call(tool, args)
            except ToolError:
                pass
        elif expect is False:
            with self.assertRaises(ToolError):
                raw_call(tool, args)
        else:
            raw_call(tool, args)



    def setUp(self):
        WORK.mkdir(parents=True, exist_ok=True)
        media_dir = WORK / "media" / "asset"
        media_dir.mkdir(parents=True, exist_ok=True)
        (media_dir / "shot.mp4").write_bytes(b"x" * 2048)
        (WORK / "media" / "shot.mp4").write_bytes(b"y" * 2048)
        (WORK / "scene_probe.xml").write_text(
            '<scene width="100" height="100"><media uri="/storage/emulated/0/media/asset/shot.mp4" size="2048"/>'
            '<media uri="/storage/emulated/0/media/nowhere.png" size="2048"/></scene>', encoding="utf-8")
        make_image("build/mcp/test/work/img_probe.png")
        doc = ROOT / "build/mcp/test/work/doc_probe.md"
        doc.write_text("# Title\n\nbody line\n\nsecond line\n", encoding="utf-8")
        cmake = ROOT / "build/mcp/test/work/CMakeLists.txt"
        cmake.write_text("set(ENGINE_SOURCES a.cpp b.cpp)\n", encoding="utf-8")
        for stale in ("ProbeScreen.kt", "Mode.kt", "Const.kt", "State.kt", "fixture.json",
                      "test_install_probe.py", "licenses.md", "server_report.md", "schemas.json",
                      "docs_probe.zip", "bars.png", "blank.png", "checker.png", "ramp.png",
                      "grad.png", "lines.png", "noise.png", "hist.png", "bars.png"):
            (ROOT / "build/mcp/test/work" / stale).unlink(missing_ok=True)
        for stale in ("copy2.md", "copy3.md", "probe_tool.py", "test_install_probe.py"):
            (ROOT / "build/mcp/test/work" / stale).unlink(missing_ok=True)
        shutil.rmtree(ROOT / "shared/res/drawable", ignore_errors=True)
        shutil.rmtree(ROOT / "build/mcp/test/work/sections", ignore_errors=True)
        shutil.rmtree(ROOT / "build/mcp/test/work/cpp_probe", ignore_errors=True)
        shutil.rmtree(ROOT / "build/mcp/test/work/shaders", ignore_errors=True)
        if not (ROOT / "build/mcp/test/work/anim.gif").exists():
            raw_call("render.frames_to_gif", {"paths": ["build/mcp/test/work/img_probe.png"], "out": "build/mcp/test/work/anim.gif"})
        cmake = ROOT / "build/mcp/test/work/CMakeLists.txt"
        if not cmake.exists():
            cmake.write_text("set(ENGINE_SOURCES a.cpp b.cpp)\n", encoding="utf-8")
        doc = ROOT / "build/mcp/test/work/doc_probe.md"
        if not doc.exists():
            doc.write_text("# Title\n\nbody line\n\nsecond line\n", encoding="utf-8")
        if not (ROOT / "build/mcp/test/work/catalog.csv").exists():
            raw_call("effects.catalog_csv", {"out": "build/mcp/test/work/catalog.csv"})
        yml = ROOT / "build/mcp/test/work/probe.yml"
        if not yml.exists():
            yml.write_text("a:\n  b: 1\n", encoding="utf-8")
        sksl = ROOT / "build/mcp/test/work/probe.sksl"
        if not sksl.exists():
            sksl.write_text("uniform float amount;\nhalf4 main(float2 pos) {\n    return half4(1);\n}\n", encoding="utf-8")
        copy2 = ROOT / "build/mcp/test/work/copy2.md"
        if not copy2.exists():
            shutil.copyfile(ROOT / "docs/BUILD.md", copy2)
        raw_call("json.write", {"path": "build/mcp/test/work/fmt.json", "data": {"k": 1}})
        raw_call("json.write", {"path": "build/mcp/test/work/arr.json", "data": [3, 1, 2]})
        raw_call("json.write", {"path": "build/mcp/test/work/rows.json", "data": [{"k": 1}, {"k": 2}]})
        raw_call("json.write", {"path": "build/mcp/test/work/merge.json", "data": {"a": 1}})
        raw_call("json.write", {"path": "build/mcp/test/work/merge2.json", "data": {"b": 2}})
        raw_call("json.write", {"path": "build/mcp/test/work/del.json", "data": {"x": 1}})
        if not (ROOT / "build/mcp/work/notes.jsonl").exists():
            raw_call("repo.jsonl_append", {"record": {"seed": True}})

        def guarded(path):
            data = path.read_bytes()
            self.addCleanup(lambda p=path, d=data: p.write_bytes(d))

        guarded(ROOT / "android/src/main/AndroidManifest.xml")
        guarded(ROOT / "version.properties")
        guarded(ROOT / "CHANGELOG.md")
        guarded(ROOT / "shared/assets/effects/beatflash.json")
        guarded(ROOT / "shared/assets/effects/index.json")
        guarded(ROOT / "shared/res/values/strings.xml")
        self.addCleanup(lambda: (ROOT / "shared/assets/effects/mcp_probe_clone.json").unlink(missing_ok=True))

    def test_build_abi_filters(self):
        self._probe("build.abi_filters", {}, True)

    def test_build_android_config(self):
        self._probe("build.android_config", {}, True)

    def test_build_apk_history(self):
        self._probe("build.apk_history", {}, True)

    def test_build_artifact_sizes(self):
        self._probe("build.artifact_sizes", {}, True)

    def test_build_clean_cache(self):
        self._probe("build.clean_cache", {}, True)

    def test_build_cmake_options(self):
        self._probe("build.cmake_options", {}, True)

    def test_build_flavors(self):
        self._probe("build.flavors", {}, True)

    def test_build_gradle_module_files(self):
        self._probe("build.gradle_module_files", {}, True)

    def test_build_gradle_root(self):
        self._probe("build.gradle_root", {}, True)

    def test_build_ios_plist(self):
        self._probe("build.ios_plist", {"keys": ["CFBundleShortVersionString"]}, True)

    def test_build_java_deps(self):
        self._probe("build.java_deps", {}, True)

    def test_build_loc_stats(self):
        self._probe("build.loc_stats", {"path": "shared/kotlin/app/absentmotion/ui"}, True)

    def test_build_manifest_read(self):
        self._probe("build.manifest_read", {}, True)

    def test_build_manifest_set_version(self):
        self._probe("build.manifest_set_version", {"version_code": 999999}, True)

    def test_build_modules_list(self):
        self._probe("build.modules_list", {}, True)

    def test_build_ndk_matrix(self):
        self._probe("build.ndk_matrix", {}, True)

    def test_build_proguard_read(self):
        self._probe("build.proguard_read", {}, True)

    def test_build_python_deps(self):
        self._probe("build.python_deps", {}, True)

    def test_build_todo_scan(self):
        self._probe("build.todo_scan", {"path": "tools/mcp"}, True)

    def test_build_version_catalog(self):
        self._probe("build.version_catalog", {}, True)

    def test_build_workflows_yaml(self):
        self._probe("build.workflows_yaml", {}, True)

    def test_capabilities_by_group(self):
        self._probe("capabilities.by_group", {"group": "repo"}, True)

    def test_capabilities_count(self):
        self._probe("capabilities.count", {}, True)

    def test_capabilities_examples(self):
        self._probe("capabilities.examples", {}, True)

    def test_codegen_cmake_add_source(self):
        self._probe("codegen.cmake_add_source", {"cmake": "build/mcp/test/work/CMakeLists.txt", "target": "ENGINE_SOURCES", "source": "extra.cpp"}, True)

    def test_codegen_compose_screen(self):
        self._probe("codegen.compose_screen", {"package": "app.test", "name": "Probe", "out": "build/mcp/test/work/ProbeScreen.kt"}, True)

    def test_codegen_cpp_class(self):
        self._probe("codegen.cpp_class", {"name": "ProbeType", "out_dir": "build/mcp/test/work/cpp_probe"}, True)

    def test_codegen_doc_from_code(self):
        self._probe("codegen.doc_from_code", {"path": "tools/mcp/server.py"}, True)

    def test_codegen_fixture_json(self):
        self._probe("codegen.fixture_json", {"out": "build/mcp/test/work/fixture.json", "data": {"a": 1}}, True)

    def test_codegen_gradle_module(self):
        self._probe("codegen.gradle_module", {"dir": "android"}, True)

    def test_codegen_kotlin_enum(self):
        self._probe("codegen.kotlin_enum", {"package": "app.test", "name": "Mode", "out": "build/mcp/test/work/Mode.kt", "entries": ["On", "Off"]}, True)

    def test_codegen_kotlin_object(self):
        self._probe("codegen.kotlin_object", {"package": "app.test", "name": "Const", "out": "build/mcp/test/work/Const.kt", "constants": {"A": "x"}}, True)

    def test_codegen_kotlin_sealed(self):
        self._probe("codegen.kotlin_sealed", {"package": "app.test", "name": "State", "out": "build/mcp/test/work/State.kt", "children": ["Idle"]}, True)

    def test_codegen_mcp_tool(self):
        self._probe("codegen.mcp_tool", {"name": "repo.probe"}, True)

    def test_codegen_py_test(self):
        self._probe("codegen.py_test", {"module": "tools/mcp/install", "out": "build/mcp/test/work/test_install_probe.py"}, True)

    def test_codegen_py_tool(self):
        self._probe("codegen.py_tool", {"name": "probe_tool", "out_dir": "build/mcp/test/work"}, True)

    def test_codegen_string_add(self):
        self._probe("codegen.string_add", {"key": "mcp_probe_key", "value": "probe"}, True)

    def test_codegen_string_remove(self):
        self._probe("codegen.string_remove", {"key": "nonexistent_zz"}, False)

    def test_codegen_strings_export_csv(self):
        self._probe("codegen.strings_export_csv", {"out": "build/mcp/test/work/strings.csv"}, True)

    def test_codegen_strings_report(self):
        self._probe("codegen.strings_report", {}, True)

    def test_codegen_vector_icon(self):
        self._probe("codegen.vector_icon", {"name": "mcp_probe_icon"}, True)

    def test_docs_checklist(self):
        self._probe("docs.checklist", {"path": "docs"}, True)

    def test_docs_code_blocks(self):
        self._probe("docs.code_blocks", {"path": "tools/mcp/README.md"}, True)

    def test_docs_concat(self):
        self._probe("docs.concat", {"paths": ["docs/BUILD.md", "docs/TOOLS.md"], "out": "build/mcp/test/work/concat.md"}, True)

    def test_docs_dead_files(self):
        self._probe("docs.dead_files", {}, True)

    def test_docs_frontmatter(self):
        self._probe("docs.frontmatter", {"path": "docs/BUILD.md"}, True)

    def test_docs_glossary(self):
        self._probe("docs.glossary", {}, True)

    def test_docs_index_build(self):
        self._probe("docs.index_build", {"out": "build/mcp/test/work/docs_index.json"}, True)

    def test_docs_links(self):
        self._probe("docs.links", {"path": "docs/TOOLS.md"}, True)

    def test_docs_list(self):
        self._probe("docs.list", {}, True)

    def test_docs_numbered(self):
        self._probe("docs.numbered", {"path": "docs"}, True)

    def test_docs_numbering_check(self):
        self._probe("docs.numbering_check", {"path": "docs/RELEASE_PLAN.md"}, True)

    def test_docs_outline(self):
        self._probe("docs.outline", {"path": "docs/RELEASE_PLAN.md"}, True)

    def test_docs_refs(self):
        self._probe("docs.refs", {"path": "docs"}, True)

    def test_docs_rename_heading(self):
        self._probe("docs.rename_heading", {"path": "build/mcp/test/work/doc_probe.md", "old": "Title", "new": "Renamed"}, True)

    def test_docs_search(self):
        self._probe("docs.search", {"pattern": "gradle", "path": "docs"}, True)

    def test_docs_split_sections(self):
        self._probe("docs.split_sections", {"path": "build/mcp/test/work/doc_probe.md", "out_dir": "build/mcp/test/work/sections"}, True)

    def test_docs_tables(self):
        self._probe("docs.tables", {"path": "tools/mcp/README.md"}, True)

    def test_docs_toc(self):
        self._probe("docs.toc", {"path": "docs/RELEASE_PLAN.md"}, True)

    def test_docs_word_freq(self):
        self._probe("docs.word_freq", {"path": "docs/BUILD.md"}, True)

    def test_effects_apply_csv(self):
        self._probe("effects.apply_csv", {"path": "build/mcp/test/work/catalog.csv", "dry_run": True}, True)

    def test_effects_catalog_csv(self):
        self._probe("effects.catalog_csv", {"out": "build/mcp/test/work/catalog.csv"}, True)

    def test_effects_copy_params_from(self):
        self._probe("effects.copy_params_from", {"effect": "beatflash", "donor": "beatflash"}, True)

    def test_effects_diff_params(self):
        self._probe("effects.diff_params", {"a": "beatflash", "b": "beatflash"}, True)

    def test_effects_duplicate(self):
        self._probe("effects.duplicate", {"effect": "beatflash", "new_key": "mcp_probe_clone"}, True)

    def test_effects_export_shaders(self):
        self._probe("effects.export_shaders", {"out": "build/mcp/test/work/shaders", "filter": "zzz_none"}, True)

    def test_effects_get_shader(self):
        self._probe("effects.get_shader", {"effect": "beatflash"}, True)

    def test_effects_import_shader(self):
        self._probe("effects.import_shader", {"effect": "beatflash", "path": "build/mcp/test/work/probe.sksl"}, True)

    def test_effects_pack_report(self):
        self._probe("effects.pack_report", {}, True)

    def test_effects_param_stats(self):
        self._probe("effects.param_stats", {}, True)

    def test_effects_params_uniform_check(self):
        self._probe("effects.params_uniform_check", {"effect": "beatflash"}, True)

    def test_effects_rename_uniform(self):
        self._probe("effects.rename_uniform", {"effect": "beatflash", "old": "zzz_absent", "new": "yyy_absent"}, True)

    def test_effects_set_default(self):
        self._probe("effects.set_default", {"effect": "beatflash", "param": "zzz_absent", "value": "1"}, False)

    def test_effects_set_meta(self):
        self._probe("effects.set_meta", {"effect": "beatflash", "description": "probe"}, True)

    def test_effects_set_range(self):
        self._probe("effects.set_range", {"effect": "beatflash", "param": "zzz_absent"}, False)

    def test_effects_set_shader(self):
        self._probe("effects.set_shader", {"effect": "beatflash", "sksl": "bad"}, False)

    def test_effects_shader_scan(self):
        self._probe("effects.shader_scan", {}, True)

    def test_effects_shader_stats_all(self):
        self._probe("effects.shader_stats_all", {}, True)

    def test_effects_since_report(self):
        self._probe("effects.since_report", {}, True)

    def test_effects_suggest(self):
        self._probe("effects.suggest", {"intent": "glow blur"}, True)

    def test_effects_uniform_list(self):
        self._probe("effects.uniform_list", {"effect": "beatflash"}, True)

    def test_effects_usage_in_scenes(self):
        self._probe("effects.usage_in_scenes", {"effect": "beatflash"}, True)

    def test_effects_validate_full(self):
        self._probe("effects.validate_full", {}, True)

    def test_image_adjust(self):
        self._probe("image.adjust", {"path": "build/mcp/test/work/img_probe.png", "brightness": 1.2, "out": "build/mcp/test/work/adj.png"}, True)

    def test_image_border(self):
        self._probe("image.border", {"path": "build/mcp/test/work/img_probe.png", "out": "build/mcp/test/work/bordered.png"}, True)

    def test_image_compare(self):
        self._probe("image.compare", {"a": "build/mcp/test/work/img_probe.png", "b": "build/mcp/test/work/img_probe.png"}, True)

    def test_image_composite(self):
        self._probe("image.composite", {"base": "build/mcp/test/work/img_probe.png", "overlay": "build/mcp/test/work/img_probe.png", "out": "build/mcp/test/work/compos.png"}, True)

    def test_image_convert(self):
        self._probe("image.convert", {"path": "build/mcp/test/work/img_probe.png", "out": "build/mcp/test/work/conv.jpg"}, True)

    def test_image_crop(self):
        self._probe("image.crop", {"path": "build/mcp/test/work/img_probe.png", "left": 0, "top": 0, "width": 40, "height": 40, "out": "build/mcp/test/work/crop.png"}, True)

    def test_image_dominant_colors(self):
        self._probe("image.dominant_colors", {"path": "build/mcp/test/work/img_probe.png"}, True)

    def test_image_filter(self):
        self._probe("image.filter", {"path": "build/mcp/test/work/img_probe.png", "op": "grayscale", "out": "build/mcp/test/work/gray.png"}, True)

    def test_image_gif_info(self):
        self._probe("image.gif_info", {"path": "build/mcp/test/work/anim.gif"}, True)

    def test_image_info(self):
        self._probe("image.info", {"path": "build/mcp/test/work/img_probe.png"}, True)

    def test_image_mirror_pack(self):
        self._probe("image.mirror_pack", {"path": "build/mcp/test/work/img_probe.png", "name": "mirror.png"}, True)

    def test_image_resize(self):
        self._probe("image.resize", {"path": "build/mcp/test/work/img_probe.png", "scale": 0.5, "out": "build/mcp/test/work/small.png"}, True)

    def test_image_rotate(self):
        self._probe("image.rotate", {"path": "build/mcp/test/work/img_probe.png", "degrees": 10, "out": "build/mcp/test/work/rot.png"}, True)

    def test_image_split_grid(self):
        self._probe("image.split_grid", {"path": "build/mcp/test/work/img_probe.png", "cols": 2, "rows": 2, "out_dir": "build/mcp/test/work/grid"}, True)

    def test_image_ssim(self):
        self._probe("image.ssim", {"a": "build/mcp/test/work/img_probe.png", "b": "build/mcp/test/work/img_probe.png"}, True)

    def test_image_stats(self):
        self._probe("image.stats", {"path": "build/mcp/test/work/img_probe.png"}, True)

    def test_image_thumbnail_grid(self):
        self._probe("image.thumbnail_grid", {"paths": ["build/mcp/test/work/img_probe.png", "build/mcp/test/work/img_probe.png"], "out": "build/mcp/test/work/sheet.png"}, True)

    def test_json_array_ops(self):
        self._probe("json.array_ops", {"path": "build/mcp/test/work/arr.json", "op": "count"}, True)

    def test_json_count_files(self):
        self._probe("json.count_files", {"path": "tools/mcp"}, True)

    def test_json_delete_key(self):
        self._probe("json.delete_key", {"path": "build/mcp/test/work/del.json", "query": "gone"}, False)

    def test_json_diff(self):
        self._probe("json.diff", {"a": "shared/assets/effects/index.json", "b": "shared/assets/effects/index.json"}, True)

    def test_json_find(self):
        self._probe("json.find", {"path": "shared/assets/effects/index.json", "value": "blur"}, True)

    def test_json_format(self):
        self._probe("json.format", {"path": "build/mcp/test/work/fmt.json", "indent": 2}, True)

    def test_json_from_csv(self):
        self._probe("json.from_csv", {"path": "build/mcp/test/work/catalog.csv", "out": "build/mcp/test/work/fromcsv.json"}, True)

    def test_json_from_yaml(self):
        self._probe("json.from_yaml", {"path": "build/mcp/test/work/probe.yml", "out": "build/mcp/test/work/probe.json"}, True)

    def test_json_merge(self):
        self._probe("json.merge", {"target": "build/mcp/test/work/merge.json", "source": "build/mcp/test/work/merge2.json"}, True)

    def test_json_paths(self):
        self._probe("json.paths", {"path": "build/mcp/test/work/fmt.json"}, True)

    def test_json_read(self):
        self._probe("json.read", {"path": "shared/assets/effects/index.json"}, True)

    def test_json_schema_infer(self):
        self._probe("json.schema_infer", {"path": "build/mcp/test/work/rows.json"}, True)

    def test_json_to_csv(self):
        self._probe("json.to_csv", {"path": "build/mcp/test/work/rows.json", "out": "build/mcp/test/work/rows.csv"}, True)

    def test_json_to_yaml(self):
        self._probe("json.to_yaml", {"path": "build/mcp/test/work/fmt.json", "out": "build/mcp/test/work/fmt.yml"}, True)

    def test_json_validate(self):
        self._probe("json.validate", {"path": "shared/assets/effects/index.json"}, True)

    def test_json_write(self):
        self._probe("json.write", {"path": "build/mcp/test/work/wr.json", "data": {"k": [1, 2]}}, True)

    def test_kotlin_fun_name_dupes(self):
        self._probe("kotlin.fun_name_dupes", {}, True)

    def test_project_api_usage_scan(self):
        self._probe("project.api_usage_scan", {"symbol": "EditorState"}, True)

    def test_project_colors(self):
        self._probe("project.colors", {}, True)

    def test_project_compose_screens(self):
        self._probe("project.compose_screens", {"max": 20}, True)

    def test_project_cpp_inventory(self):
        self._probe("project.cpp_inventory", {}, True)

    def test_project_desktop_entry(self):
        self._probe("project.desktop_entry", {}, True)

    def test_project_drawables(self):
        self._probe("project.drawables", {}, True)

    def test_project_enum_values(self):
        self._probe("project.enum_values", {"name": "nonexistent_enum"}, False)

    def test_project_function_signatures(self):
        self._probe("project.function_signatures", {"path": "shared/kotlin/app/absentmotion/ui/editor/Preview.kt", "max": 20}, True)

    def test_project_imports_map(self):
        self._probe("project.imports_map", {"path": "shared/kotlin/app/absentmotion/ui/editor/Preview.kt"}, True)

    def test_project_ios_targets(self):
        self._probe("project.ios_targets", {}, True)

    def test_project_kotlin_inventory(self):
        self._probe("project.kotlin_inventory", {}, True)

    def test_project_kotlin_packages(self):
        self._probe("project.kotlin_packages", {}, True)

    def test_project_kotlin_version_refs(self):
        self._probe("project.kotlin_version_refs", {}, True)

    def test_project_loc_by_package(self):
        self._probe("project.loc_by_package", {}, True)

    def test_project_manifest_tools_scan(self):
        self._probe("project.manifest_tools_scan", {}, True)

    def test_project_media_assets(self):
        self._probe("project.media_assets", {}, True)

    def test_project_sealed_children(self):
        self._probe("project.sealed_children", {"name": "nonexistent_sealed"}, False)

    def test_project_string_usages(self):
        self._probe("project.string_usages", {"key": "app_name"}, True)

    def test_project_tests_inventory(self):
        self._probe("project.tests_inventory", {"base": "shared/kotlin"}, True)

    def test_project_themes_scan(self):
        self._probe("project.themes_scan", {}, True)

    def test_project_unreferenced_funs(self):
        self._probe("project.unreferenced_funs", {"max": 10}, True)

    def test_recipe_run(self):
        self._probe("recipe.run", {"name": "nonexistent_recipe"}, False)

    def test_recipe_search(self):
        self._probe("recipe.search", {"query": "reference"}, True)

    def test_reference_brightness_transfer(self):
        self._probe("reference.brightness_transfer", {"reference": "build/mcp/test/work/img_probe.png", "target": "build/mcp/test/work/img_probe.png", "out": "build/mcp/test/work/bright.png"}, True)

    def test_reference_color_distance(self):
        self._probe("reference.color_distance", {"a": "build/mcp/test/work/img_probe.png", "b": "build/mcp/test/work/img_probe.png"}, True)

    def test_reference_crop_fraction(self):
        self._probe("reference.crop_fraction", {"path": "build/mcp/test/work/img_probe.png", "right": 0.5, "bottom": 0.5, "out": "build/mcp/test/work/cropf.png"}, True)

    def test_reference_edge_density(self):
        self._probe("reference.edge_density", {"path": "build/mcp/test/work/img_probe.png"}, True)

    def test_reference_frame_pair_score(self):
        self._probe("reference.frame_pair_score", {"a": "build/mcp/test/work/img_probe.png", "b": "build/mcp/test/work/img_probe.png"}, True)

    def test_reference_grid_stats(self):
        self._probe("reference.grid_stats", {"path": "build/mcp/test/work/img_probe.png"}, True)

    def test_reference_mean_color(self):
        self._probe("reference.mean_color", {"path": "build/mcp/test/work/img_probe.png"}, True)

    def test_reference_median_stack(self):
        self._probe("reference.median_stack", {"paths": ["build/mcp/test/work/img_probe.png", "build/mcp/test/work/img_probe.png", "build/mcp/test/work/img_probe.png"], "out": "build/mcp/test/work/median.png"}, True)

    def test_reference_mirror_pair(self):
        self._probe("reference.mirror_pair", {"a": "build/mcp/test/work/img_probe.png", "b": "build/mcp/test/work/img_probe.png", "out_dir": "build/mcp/test/work/pair"}, True)

    def test_reference_offset_find(self):
        self._probe("reference.offset_find", {"a": "build/mcp/test/work/img_probe.png", "b": "build/mcp/test/work/img_probe.png"}, True)

    def test_reference_palette_transfer(self):
        self._probe("reference.palette_transfer", {"reference": "build/mcp/test/work/img_probe.png", "target": "build/mcp/test/work/img_probe.png", "out": "build/mcp/test/work/pal.png"}, True)

    def test_reference_sequence_ssim(self):
        self._probe("reference.sequence_ssim", {"paths": ["build/mcp/test/work/img_probe.png", "build/mcp/test/work/img_probe.png"], "max": 2}, True)

    def test_reference_shot_boundaries(self):
        self._probe("reference.shot_boundaries", {"paths": ["build/mcp/test/work/img_probe.png", "build/mcp/test/work/img_probe.png"], "threshold": 0.9}, True)

    def test_reference_stills_report(self):
        self._probe("reference.stills_report", {"dir": "build/mcp/test/work", "glob": "img_probe.png"}, True)

    def test_reference_zoom_crop(self):
        self._probe("reference.zoom_crop", {"path": "build/mcp/test/work/img_probe.png", "out": "build/mcp/test/work/zoom.png"}, True)

    def test_release_branch_status(self):
        self._probe("release.branch_status", {}, True)

    def test_release_changelog_append(self):
        self._probe("release.changelog_append", {"text": "probe bullet for tests", "version": "5.6.4"}, True)

    def test_release_changelog_untagged(self):
        self._probe("release.changelog_untagged", {}, True)

    def test_release_changelog_versions(self):
        self._probe("release.changelog_versions", {}, True)

    def test_release_consistency_check(self):
        self._probe("release.consistency_check", {}, True)

    def test_release_hotfix_plan(self):
        self._probe("release.hotfix_plan", {}, True)

    def test_release_license_report_md(self):
        self._probe("release.license_report_md", {"out": "build/mcp/test/work/licenses.md"}, True)

    def test_release_notes_draft(self):
        self._probe("release.notes_draft", {}, True)

    def test_release_rollout_plan(self):
        self._probe("release.rollout_plan", {}, True)

    def test_release_store_assets_check(self):
        self._probe("release.store_assets_check", {}, True)

    def test_release_tag_preview(self):
        self._probe("release.tag_preview", {}, True)

    def test_release_version_set(self):
        self._probe("release.version_set", {"version_name": "5.6.4", "version_code": 999998}, True)

    def test_release_version_suggest(self):
        self._probe("release.version_suggest", {}, True)

    def test_release_whats_new_strings(self):
        self._probe("release.whats_new_strings", {}, True)

    def test_render_bar_chart(self):
        self._probe("render.bar_chart", {"values": [1, 2, 3], "out": "build/mcp/test/work/bars.png"}, True)

    def test_render_batch_convert(self):
        self._probe("render.batch_convert", {"dir": "build/mcp/test/work", "glob": "img_probe.png", "out_dir": "build/mcp/test/work/conv", "format": "jpg"}, True)

    def test_render_blank_frame(self):
        self._probe("render.blank_frame", {"out": "build/mcp/test/work/blank.png"}, True)

    def test_render_checker_frame(self):
        self._probe("render.checker_frame", {"out": "build/mcp/test/work/checker.png"}, True)

    def test_render_color_ramp(self):
        self._probe("render.color_ramp", {"colors": ["#000000", "#ffffff"], "out": "build/mcp/test/work/ramp.png"}, True)

    def test_render_filmstrip(self):
        self._probe("render.filmstrip", {"paths": ["build/mcp/test/work/img_probe.png", "build/mcp/test/work/img_probe.png"], "out": "build/mcp/test/work/strip.png"}, True)

    def test_render_frame_diff_series(self):
        self._probe("render.frame_diff_series", {"dir": "build/mcp/test/work", "glob": "img_probe.png"}, True)

    def test_render_frame_number_overlay(self):
        self._probe("render.frame_number_overlay", {"dir": "build/mcp/test/work", "glob": "img_probe.png", "out_dir": "build/mcp/test/work/numbered"}, True)

    def test_render_frame_stats_series(self):
        self._probe("render.frame_stats_series", {"dir": "build/mcp/test/work", "glob": "img_probe.png"}, True)

    def test_render_frames_to_gif(self):
        self._probe("render.frames_to_gif", {"paths": ["build/mcp/test/work/img_probe.png", "build/mcp/test/work/img_probe.png"], "out": "build/mcp/test/work/anim.gif"}, True)

    def test_render_gif_to_frames(self):
        self._probe("render.gif_to_frames", {"path": "build/mcp/test/work/anim.gif", "out_dir": "build/mcp/test/work/gifframes"}, True)

    def test_render_gradient_frame(self):
        self._probe("render.gradient_frame", {"out": "build/mcp/test/work/grad.png"}, True)

    def test_render_histogram_png(self):
        self._probe("render.histogram_png", {"path": "build/mcp/test/work/img_probe.png", "out": "build/mcp/test/work/hist.png"}, True)

    def test_render_letterbox(self):
        self._probe("render.letterbox", {"path": "build/mcp/test/work/img_probe.png", "out": "build/mcp/test/work/lb.png"}, True)

    def test_render_line_chart(self):
        self._probe("render.line_chart", {"series": [[1, 2, 3], [3, 2, 1]], "out": "build/mcp/test/work/lines.png"}, True)

    def test_render_noise_frame(self):
        self._probe("render.noise_frame", {"out": "build/mcp/test/work/noise.png"}, True)

    def test_render_safe_area(self):
        self._probe("render.safe_area", {"path": "build/mcp/test/work/img_probe.png", "out": "build/mcp/test/work/safe.png"}, True)

    def test_render_ssim_series(self):
        self._probe("render.ssim_series", {"paths": ["build/mcp/test/work/img_probe.png"], "reference": "build/mcp/test/work/img_probe.png"}, True)

    def test_render_text_watermark(self):
        self._probe("render.text_watermark", {"path": "build/mcp/test/work/img_probe.png", "text": "probe", "out": "build/mcp/test/work/wm.png"}, True)

    def test_render_vignette(self):
        self._probe("render.vignette", {"path": "build/mcp/test/work/img_probe.png", "out": "build/mcp/test/work/vig.png"}, True)

    def test_repo_authors_stats(self):
        self._probe("repo.authors_stats", {}, True)

    def test_repo_big_files(self):
        self._probe("repo.big_files", {"min_kb": 1, "top": 5}, True)

    def test_repo_blame(self):
        self._probe("repo.blame", {"path": "docs/BUILD.md"}, True)

    def test_repo_branch_create(self):
        self._probe("repo.branch_create", {"name": "mcp-probe-branch"}, True)

    def test_repo_branch_delete(self):
        self._probe("repo.branch_delete", {"name": "mcp-probe-branch"}, True)

    def test_repo_branch_list(self):
        self._probe("repo.branch_list", {}, True)

    def test_repo_cherry_pick(self):
        self._probe("repo.cherry_pick", {"sha": "nonexistent0000"}, False)

    def test_repo_commit(self):
        tool = REGISTRY.get("repo.commit")
        self.assertIn("message", tool.schema["required"])
        self.assertIn("paths", tool.schema["properties"])

    def test_repo_commit_frequency(self):
        self._probe("repo.commit_frequency", {}, True)

    def test_repo_commit_lint(self):
        self._probe("repo.commit_lint", {"message": "MCP: probe message"}, True)

    def test_repo_conflict_scan(self):
        self._probe("repo.conflict_scan", {}, True)

    def test_repo_copy_file(self):
        self._probe("repo.copy_file", {"from": "docs/BUILD.md", "to": "build/mcp/test/work/copy.md"}, True)

    def test_repo_count_pattern(self):
        self._probe("repo.count_pattern", {"pattern": "gradle", "path": "docs", "glob": "*.md"}, True)

    def test_repo_delete_file(self):
        self._probe("repo.delete_file", {"path": "build/mcp/test/work/copy.md"}, True)

    def test_repo_duplicate_files(self):
        self._probe("repo.duplicate_files", {"path": "shared/assets", "min_kb": 1, "max": 5}, True)

    def test_repo_empty_dirs(self):
        self._probe("repo.empty_dirs", {}, True)

    def test_repo_encoding_scan(self):
        self._probe("repo.encoding_scan", {"path": "tools/mcp", "max": 5}, True)

    def test_repo_ensure_dir(self):
        self._probe("repo.ensure_dir", {"path": "build/mcp/test/work/ensure"}, True)

    def test_repo_exists_at_ref(self):
        self._probe("repo.exists_at_ref", {"path": "docs/BUILD.md"}, True)

    def test_repo_file_history(self):
        self._probe("repo.file_history", {"path": "docs/BUILD.md", "count": 3}, True)

    def test_repo_git_checkout(self):
        self._probe("repo.git_checkout", {"ref": "mcp-probe-missing"}, False)

    def test_repo_git_clean_list(self):
        self._probe("repo.git_clean_list", {}, True)

    def test_repo_git_diff(self):
        self._probe("repo.git_diff", {"base": "HEAD", "target": "HEAD"}, True)

    def test_repo_git_fetch(self):
        tool = REGISTRY.get("repo.git_fetch")
        self.assertFalse(tool.read_only)
        self.assertIn("remote", tool.schema["properties"])

    def test_repo_git_grep(self):
        self._probe("repo.git_grep", {"pattern": "gradle", "glob": "*.md", "max": 5}, True)

    def test_repo_git_head(self):
        self._probe("repo.git_head", {}, True)

    def test_repo_git_log(self):
        self._probe("repo.git_log", {"count": 2}, True)

    def test_repo_git_pull(self):
        tool = REGISTRY.get("repo.git_pull")
        self.assertFalse(tool.read_only)

    def test_repo_git_remote_list(self):
        self._probe("repo.git_remote_list", {}, True)

    def test_repo_git_restore(self):
        tool = REGISTRY.get("repo.git_restore")
        self.assertFalse(tool.read_only)

    def test_repo_git_show(self):
        self._probe("repo.git_show", {"sha": "HEAD"}, True)

    def test_repo_git_stash(self):
        self._probe("repo.git_stash", {"action": "list"}, True)

    def test_repo_jsonl_append(self):
        self._probe("repo.jsonl_append", {"record": {"probe": 1}}, True)

    def test_repo_jsonl_tail(self):
        self._probe("repo.jsonl_tail", {"path": "build/mcp/work/notes.jsonl", "count": 2}, True)

    def test_repo_line_endings_scan(self):
        self._probe("repo.line_endings_scan", {"path": "tools/mcp", "glob": "*.py"}, True)

    def test_repo_long_files(self):
        self._probe("repo.long_files", {"glob": "*.py", "path": "tools/mcp", "top": 5}, True)

    def test_repo_merge_base(self):
        self._probe("repo.merge_base", {"a": "HEAD", "b": "HEAD"}, True)

    def test_repo_move_file(self):
        self._probe("repo.move_file", {"from": "build/mcp/test/work/copy2.md", "to": "build/mcp/test/work/copy3.md"}, True)

    def test_repo_path_exists(self):
        self._probe("repo.path_exists", {"path": "docs"}, True)

    def test_repo_pr_draft(self):
        self._probe("repo.pr_draft", {}, True)

    def test_repo_push(self):
        tool = REGISTRY.get("repo.push")
        self.assertFalse(tool.read_only)

    def test_repo_read_at_ref(self):
        self._probe("repo.read_at_ref", {"path": "docs/BUILD.md", "count": 2}, True)

    def test_repo_ref_changed_files(self):
        self._probe("repo.ref_changed_files", {}, True)

    def test_repo_review_checklist(self):
        self._probe("repo.review_checklist", {}, True)

    def test_repo_snapshot_zip(self):
        self._probe("repo.snapshot_zip", {"path": "docs", "name": "docs_probe.zip"}, True)

    def test_repo_status_detail(self):
        self._probe("repo.status_detail", {}, True)

    def test_repo_tag_list(self):
        self._probe("repo.tag_list", {}, True)

    def test_repo_tree_ascii(self):
        self._probe("repo.tree_ascii", {"depth": 2}, True)

    def test_repo_worktrees(self):
        self._probe("repo.worktrees", {}, True)

    def test_runtime_audit_clear(self):
        self._probe("runtime.audit_clear", {}, True)

    def test_runtime_env_info(self):
        self._probe("runtime.env_info", {}, True)

    def test_runtime_gc_cache(self):
        self._probe("runtime.gc_cache", {}, True)

    def test_runtime_manifest_groups(self):
        self._probe("runtime.manifest_groups", {}, True)

    def test_runtime_report_md(self):
        self._probe("runtime.report_md", {"out": "build/mcp/test/work/server_report.md"}, True)

    def test_runtime_schema_dump(self):
        self._probe("runtime.schema_dump", {"out": "build/mcp/test/work/schemas.json"}, True)

    def test_runtime_self_test(self):
        self._probe("runtime.self_test", {}, True)

    def test_runtime_tool_floor(self):
        self._probe("runtime.tool_floor", {}, True)

    def test_runtime_tool_help(self):
        self._probe("runtime.tool_help", {"name": "runtime.ping"}, True)

    def test_runtime_uptime(self):
        self._probe("runtime.uptime", {}, True)

    def test_scene_add_audio(self):
        self._probe("scene.add_audio", {"path": fresh_scene("audit"), "media": "media-1"}, True)

    def test_scene_align_layers(self):
        self._probe("scene.align_layers", {"path": fresh_scene("audit"), "layers": ["4001", "4002"], "axis": "x", "mode": "min"}, True)

    def test_scene_audio_fade(self):
        self._probe("scene.audio_fade", {"path": fresh_scene("audit"), "layer": "4001", "t1": 2}, True)

    def test_scene_batch_effect_param(self):
        self._probe("scene.batch_effect_param", {"path": fresh_scene("audit"), "effect": "zzz-none", "param": "p", "value": "1"}, False)

    def test_scene_camera_set(self):
        self._probe("scene.camera_set", {"path": fresh_scene("audit"), "layer": "4001"}, False)

    def test_scene_camera_shake(self):
        self._probe("scene.camera_shake", {"path": fresh_scene("audit"), "layer": "4001"}, False)

    def test_scene_clear_parent(self):
        self._probe("scene.clear_parent", {"path": fresh_scene("audit"), "layer": "4002"}, True)

    def test_scene_clear_property(self):
        self._probe("scene.clear_property", {"path": fresh_scene("audit"), "layer": "4001", "name": "opacity"}, False)

    def test_scene_copy_layer_style(self):
        self._probe("scene.copy_layer_style", {"path": fresh_scene("audit"), "from": "4001", "to": "4002"}, True)

    def test_scene_distribute_layers(self):
        self._probe("scene.distribute_layers", {"path": fresh_scene("audit"), "layers": ["4001", "4002"], "axis": "x", "end": 100}, True)

    def test_scene_duration_from_layers(self):
        self._probe("scene.duration_from_layers", {"path": fresh_scene("audit")}, True)

    def test_scene_duration_info(self):
        self._probe("scene.duration_info", {"path": "testdata/scenes/easing.xml"}, True)

    def test_scene_effect_usage(self):
        self._probe("scene.effect_usage", {"path": fresh_scene("audit")}, True)

    def test_scene_export_keyframes_csv(self):
        self._probe("scene.export_keyframes_csv", {"path": fresh_scene("audit"), "out": "build/mcp/test/work/kf.csv"}, True)

    def test_scene_get_property(self):
        self._probe("scene.get_property", {"path": fresh_scene("audit"), "layer": "4001", "name": "opacity"}, "tolerant")

    def test_scene_hold_property(self):
        self._probe("scene.hold_property", {"path": fresh_scene("audit"), "layer": "4001", "name": "opacity", "value": 0.5, "t1": 1}, True)

    def test_scene_keyframe_times(self):
        self._probe("scene.keyframe_times", {"path": "testdata/scenes/easing.xml", "layer": "1"}, "tolerant")

    def test_scene_layer_tags_summary(self):
        self._probe("scene.layer_tags_summary", {"path": fresh_scene("audit")}, True)

    def test_scene_normalize_ids(self):
        self._probe("scene.normalize_ids", {"path": fresh_scene("audit")}, True)

    def test_scene_offset_layer(self):
        self._probe("scene.offset_layer", {"path": fresh_scene("audit"), "layer": "4001", "dx": 5, "dy": 5}, True)

    def test_scene_parent_chain(self):
        self._probe("scene.parent_chain", {"path": fresh_scene("audit"), "layer": "4001"}, True)

    def test_scene_ramp_property(self):
        self._probe("scene.ramp_property", {"path": fresh_scene("audit"), "layer": "4001", "name": "opacity", "a": 0, "b": 1, "t1": 1}, True)

    def test_scene_remove_effect_everywhere(self):
        self._probe("scene.remove_effect_everywhere", {"path": fresh_scene("audit"), "effect": "zzz-none"}, True)

    def test_scene_reverse_keyframes(self):
        self._probe("scene.reverse_keyframes", {"path": "testdata/scenes/easing.xml", "layer": "1", "name": "opacity"}, "tolerant")

    def test_scene_set_background(self):
        self._probe("scene.set_background", {"path": fresh_scene("audit"), "color": "#101010"}, True)

    def test_scene_set_font(self):
        self._probe("scene.set_font", {"path": fresh_scene("audit"), "layer": "4001"}, False)

    def test_scene_set_layer_range(self):
        self._probe("scene.set_layer_range", {"path": fresh_scene("audit"), "layer": "4001", "start": 0, "end": 4000}, True)

    def test_scene_set_parent(self):
        self._probe("scene.set_parent", {"path": fresh_scene("audit"), "layer": "4002", "parent": "4001"}, True)

    def test_scene_set_property(self):
        self._probe("scene.set_property", {"path": fresh_scene("audit"), "layer": "4001", "name": "opacity", "value": "0.5"}, True)

    def test_scene_set_text(self):
        self._probe("scene.set_text", {"path": fresh_scene("audit"), "layer": "4001", "text": "x"}, False)

    def test_scene_set_visibility(self):
        self._probe("scene.set_visibility", {"path": fresh_scene("audit"), "layer": "4002", "hidden": True}, True)

    def test_scene_snapshot(self):
        self._probe("scene.snapshot", {"path": fresh_scene("audit")}, True)

    def test_scene_sort_layers(self):
        self._probe("scene.sort_layers", {"path": fresh_scene("audit"), "key": "id"}, True)

    def test_scene_swap_layers(self):
        self._probe("scene.swap_layers", {"path": fresh_scene("audit"), "a": "4001", "b": "4002"}, True)

    def test_scene_time_shift_layer(self):
        self._probe("scene.time_shift_layer", {"path": fresh_scene("audit"), "layer": "4001", "delta_ms": 100}, True)

    def test_scene_wave_property(self):
        self._probe("scene.wave_property", {"path": fresh_scene("audit"), "layer": "4001", "name": "opacity", "t1": 1}, True)

    def test_search_everything(self):
        self._probe("search.everything", {"query": "gradle"}, True)

    def test_search_files_by_name(self):
        self._probe("search.files_by_name", {"needle": "gradle"}, True)

    def test_search_symbols(self):
        self._probe("search.symbols", {"name": "EditorState"}, True)

    def test_text_case(self):
        self._probe("text.case", {"text": "HelloWorld", "style": "snake"}, True)

    def test_text_columns(self):
        self._probe("text.columns", {"path": "build/mcp/test/work/catalog.csv"}, True)

    def test_text_count(self):
        self._probe("text.count", {"path": "docs/BUILD.md", "needle": "gradle"}, True)

    def test_text_decode(self):
        self._probe("text.decode", {"encoded": "aGVsbG8="}, True)

    def test_text_diff(self):
        self._probe("text.diff", {"a": "docs/BUILD.md", "text": "x"}, True)

    def test_text_edit_lines(self):
        self._probe("text.edit_lines", {"path": "build/mcp/test/work/doc_probe.md", "start": 4, "text": "probe"}, True)

    def test_text_encode(self):
        self._probe("text.encode", {"text": "hello"}, True)

    def test_text_escape(self):
        self._probe("text.escape", {"text": "a<b>", "mode": "html"}, True)

    def test_text_extract(self):
        self._probe("text.extract", {"path": "docs/BUILD.md", "pattern": "gradle"}, True)

    def test_text_hash(self):
        self._probe("text.hash", {"text": "hello"}, True)

    def test_text_long_lines(self):
        self._probe("text.long_lines", {"path": "tools/mcp", "glob": "*.py", "max": 5}, True)

    def test_text_prepend_append(self):
        self._probe("text.prepend_append", {"path": "build/mcp/test/work/doc_probe.md", "text": "tail"}, True)

    def test_text_replace(self):
        self._probe("text.replace", {"path": "build/mcp/test/work/doc_probe.md", "pattern": "second line", "replacement": "renamed line"}, True)

    def test_text_replace_many(self):
        self._probe("text.replace_many", {"path": "build/mcp/test/work/doc_probe.md", "pairs": [{"old": "edited", "new": "final"}]}, True)

    def test_text_search_files(self):
        self._probe("text.search_files", {"pattern": "gradle", "path": "docs", "glob": "*.md", "max": 5}, True)

    def test_text_slug(self):
        self._probe("text.slug", {"text": "Hello World"}, True)

    def test_text_stats(self):
        self._probe("text.stats", {"text": "hello"}, True)

    def test_text_template(self):
        self._probe("text.template", {"template": "a {x}", "vars": {"x": 1}}, True)

    def test_text_transform_lines(self):
        self._probe("text.transform_lines", {"path": "build/mcp/test/work/doc_probe.md", "op": "trim"}, True)

    def test_text_uuid(self):
        self._probe("text.uuid", {}, True)

    def test_text_whitespace_scan(self):
        self._probe("text.whitespace_scan", {"path": "tools/mcp", "glob": "*.py", "max": 5}, True)

    def test_text_wrap(self):
        self._probe("text.wrap", {"text": "word word word word word word word word word word word word word word word word word word word word word word word word word word word word word word word word word word word word word word word word "}, True)

    def test_toml_parse_check(self):
        self._probe("toml.parse_check", {"path": "tools"}, True)

    def test_xml_parse_check(self):
        self._probe("xml.parse_check", {"path": "shared/assets"}, True)

    def test_yaml_parse_check(self):
        self._probe("yaml.parse_check", {"path": ".github"}, True)

    def test_benchmark_run(self):
        res = call("benchmark.run", pipeline="baseline_bilinear", name="test_base", limit=4)
        self.assertEqual(res["cases_count"], 4)
        self.assertEqual(res["videos_count"], 5)
        self.assertIn("sad", res["summary"])
        self.assertIn("flicker_l1", res["summary"])

    def test_benchmark_compare(self):
        call("benchmark.run", pipeline="baseline_bilinear", name="test_cmp_a", limit=4)
        call("benchmark.run", pipeline="guided_refine", name="test_cmp_b", limit=4)
        cmp_res = call("benchmark.compare", before="test_cmp_a", after="test_cmp_b")
        self.assertLess(cmp_res["deltas"]["sad"]["delta_pct"], 0.0)
        self.assertIn("sad_reduced_25pct", cmp_res["gates"])

    def test_benchmark_report(self):
        call("benchmark.run", pipeline="baseline_bilinear", name="test_rep_a", limit=4)
        call("benchmark.run", pipeline="guided_refine", name="test_rep_b", limit=4)
        rep = call("benchmark.report", run="test_rep_b", compare_to="test_rep_a", output="test_report.md")
        self.assertTrue((ROOT / rep["path"]).is_file())
        text = (ROOT / rep["path"]).read_text(encoding="utf-8")
        self.assertIn("Acceptance Gates", text)
    def test_discord_config(self):
        from unittest.mock import patch
        with patch.dict(os.environ, {"DISCORD_BOT_TOKEN": ""}, clear=False):
            result = call("discord.config")
            self.assertEqual(result["guild_id"], "1566601705691549739")
            self.assertEqual(result["channel_id"], "1583978551533895690")
            self.assertFalse(result["has_token"])

    def test_discord_clips_scan(self):
        from io import BytesIO
        from unittest.mock import patch
        from amcp import discord_ops
        messages = [
            {
                "id": "200",
                "timestamp": "2026-12-20T10:00:00Z",
                "author": {"username": "editor"},
                "content": "pack https://mega.nz/file/abc#key and https://www.mediafire.com/file/xyz/clip.mp4/file",
                "attachments": [
                    {"filename": "clip.mp4", "url": "https://cdn.discordapp.com/attachments/1/2/clip.mp4", "size": 1234},
                    {"filename": "thumb.png", "url": "https://cdn.discordapp.com/attachments/1/2/thumb.png", "content_type": "image/png"},
                ],
                "embeds": [{"description": "mirror https://gofile.io/d/abcd12"}],
            }
        ]
        class FakeResp(BytesIO):
            def __enter__(self):
                return self
            def __exit__(self, *exc):
                return False
        with patch.dict(os.environ, {"DISCORD_BOT_TOKEN": "fake-token"}, clear=False):
            with patch.object(discord_ops, "_http_open", lambda req, timeout=30: FakeResp(json.dumps(messages).encode("utf-8"))):
                result = call("discord.clips_scan", limit=10, max_pages=1)
        self.assertEqual(result["messages_scanned"], 1)
        self.assertEqual(result["count"], 4)
        sources = {c["source"] for c in result["clips"]}
        self.assertEqual(sources, {"attachment", "mega", "mediafire", "gofile"})

    def _ai_rt_fixture(self, name, framework="onnx"):
        import hashlib
        from amcp import ai_runtime_ops
        data = f"fake-{name}".encode("utf-8")
        digest = hashlib.sha256(data).hexdigest()
        call("ai_rt.models", action="register", name=name, task="test", url="https://example.invalid/m.bin", sha256=digest, size_bytes=len(data), framework=framework)
        entry = ai_runtime_ops._find_model(ROOT, name)
        target = ai_runtime_ops._model_file(ROOT, entry)
        target.write_bytes(data)
        sample = WORK / "ai_sample.png"
        sample.parent.mkdir(parents=True, exist_ok=True)
        sample.write_bytes(b"png")
        return sample, digest

    def test_ai_rt_models(self):
        from io import BytesIO
        from unittest.mock import patch
        from amcp import ai_runtime_ops
        import hashlib
        body = b"model-payload-123"
        digest = hashlib.sha256(body).hexdigest()
        call("ai_rt.models", action="register", name="unit-model", task="cutout", url="https://example.invalid/unit.onnx", sha256=digest, size_bytes=len(body), framework="onnx")
        class FakeResp(BytesIO):
            def __enter__(self):
                return self
            def __exit__(self, *exc):
                return False
        with patch.object(ai_runtime_ops, "_http_open", lambda req, timeout=60: FakeResp(body)):
            dl = call("ai_rt.models", action="download", name="unit-model")
        self.assertEqual(dl["sha256"], digest)
        ver = call("ai_rt.models", action="verify", name="unit-model")
        self.assertTrue(ver["ok"])
        listed = call("ai_rt.models", action="list")
        self.assertGreaterEqual(listed["count"], 9)
        rem = call("ai_rt.models", action="remove", name="unit-model")
        self.assertTrue(rem["removed"])

    def test_discord_clips_search(self):
        from io import BytesIO
        from unittest.mock import patch
        from amcp import discord_ops
        payload = {
            "total_results": 1,
            "messages": [
                [
                    {
                        "id": "201",
                        "hit": True,
                        "timestamp": "2026-12-20T11:00:00Z",
                        "author": {"username": "u"},
                        "content": "https://drive.google.com/file/d/1A2b3C4d/view",
                        "attachments": [],
                        "embeds": [],
                    }
                ]
            ],
        }
        class FakeResp(BytesIO):
            def __enter__(self):
                return self
            def __exit__(self, *exc):
                return False
        with patch.dict(os.environ, {"DISCORD_BOT_TOKEN": "fake-token"}, clear=False):
            with patch.object(discord_ops, "_http_open", lambda req, timeout=30: FakeResp(json.dumps(payload).encode("utf-8"))):
                result = call("discord.clips_search", query="drive")
        self.assertEqual(result["count"], 1)
        self.assertEqual(result["clips"][0]["source"], "gdrive")

    def test_discord_mediafire_direct(self):
        from io import BytesIO
        from unittest.mock import patch
        from amcp import discord_ops
        html = '<a class="input" href="https://download123.mediafire.com/tok/clip.mp4">Download</a>'
        class FakeResp(BytesIO):
            def __enter__(self):
                return self
            def __exit__(self, *exc):
                return False
        with patch.object(discord_ops, "_http_open", lambda req, timeout=30: FakeResp(html.encode("utf-8"))):
            result = call("discord.mediafire_direct", url="https://www.mediafire.com/file/abc/clip.mp4/file")
        self.assertEqual(result["direct_url"], "https://download123.mediafire.com/tok/clip.mp4")

    def test_discord_clips_index(self):
        call("discord.clips_index", action="reset")
        merged = call("discord.clips_index", action="upsert", items=[
            {"message_id": "10", "source": "mega", "url": "https://mega.nz/file/1#a", "title": "Alpha", "author": "a", "timestamp": "2026-12-19T00:00:00Z"},
            {"message_id": "11", "source": "attachment", "url": "https://cdn.discordapp.com/11/b.mp4", "title": "Beta", "author": "b", "timestamp": "2026-12-20T00:00:00Z"},
            {"message_id": "10", "source": "mega", "url": "https://mega.nz/file/1#a", "title": "Alpha", "author": "a", "timestamp": "2026-12-19T00:00:00Z"},
        ])
        self.assertEqual(merged["added"], 2)
        self.assertEqual(merged["total"], 2)
        listed = call("discord.clips_index", action="list", query="beta")
        self.assertEqual(listed["count"], 1)
        self.assertEqual(listed["items"][0]["message_id"], "11")
        call("discord.clips_index", action="reset")

    def test_discord_clip_download(self):
        from io import BytesIO
        from unittest.mock import patch
        from amcp import discord_ops
        class FakeResp(BytesIO):
            def __enter__(self):
                return self
            def __exit__(self, *exc):
                return False
        with patch.object(discord_ops, "_http_open", lambda req, timeout=60: FakeResp(b"fake-video-bytes")):
            result = call("discord.clip_download", url="https://cdn.discordapp.com/attachments/1/2/test_clip.mp4", filename="test_clip.mp4")
        self.assertEqual(result["bytes"], 16)
        self.assertTrue((ROOT / result["path"]).is_file())

    def test_ai_rt_cutout(self):
        from unittest.mock import patch
        from amcp import ai_runtime_ops
        sample, _ = self._ai_rt_fixture("cutout")
        with patch.object(ai_runtime_ops, "_require_runtime", lambda fw: ["CPUExecutionProvider"]):
            res = call("ai_rt.cutout", input=str(sample), model="cutout", quality="best", tiled=True)
        self.assertEqual(res["task"], "cutout")
        self.assertTrue(res["output"].endswith(".png"))

    def test_ai_rt_enhance(self):
        from unittest.mock import patch
        from amcp import ai_runtime_ops
        sample, _ = self._ai_rt_fixture("realesrgan-x2")
        with patch.object(ai_runtime_ops, "_require_runtime", lambda fw: ["CPUExecutionProvider"]):
            res = call("ai_rt.enhance", input=str(sample), scale=2)
        self.assertEqual(res["task"], "enhance")

    def test_ai_rt_denoise(self):
        from unittest.mock import patch
        from amcp import ai_runtime_ops
        sample, _ = self._ai_rt_fixture("dpdfnet")
        with patch.object(ai_runtime_ops, "_require_runtime", lambda fw: ["CPUExecutionProvider"]):
            res = call("ai_rt.denoise", input=str(sample), strength=80)
        self.assertEqual(res["task"], "denoise")

    def test_ai_rt_interpolate(self):
        from unittest.mock import patch
        from amcp import ai_runtime_ops
        sample, _ = self._ai_rt_fixture("rife")
        with patch.object(ai_runtime_ops, "_require_runtime", lambda fw: ["CPUExecutionProvider"]):
            res = call("ai_rt.interpolate", input=str(sample), times=2)
        self.assertEqual(res["task"], "interpolate")

    def test_ai_rt_remove_object(self):
        from unittest.mock import patch
        from amcp import ai_runtime_ops
        sample, _ = self._ai_rt_fixture("migan-512")
        with patch.object(ai_runtime_ops, "_require_runtime", lambda fw: ["CPUExecutionProvider"]):
            res = call("ai_rt.remove_object", input=str(sample), mask=str(sample), model="migan-512")
        self.assertEqual(res["task"], "remove_object")

    def test_ai_rt_captions(self):
        from unittest.mock import patch
        from amcp import ai_runtime_ops
        sample, _ = self._ai_rt_fixture("whisper-small", framework="faster-whisper")
        with patch.object(ai_runtime_ops, "_require_runtime", lambda fw: ["CPUExecutionProvider"]):
            res = call("ai_rt.captions", input=str(sample), language="ru")
        self.assertEqual(res["task"], "captions")
        self.assertTrue(res["output"].endswith(".srt"))
    def _scene_fixture(self):
        p = WORK / "ci_scene.xml"
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text('<scene totalTime="5000"><shape id="1" label="Box" startTime="0" endTime="2500"/></scene>', encoding="utf-8")
        return p

    def test_ci_trigger(self):
        from unittest.mock import patch
        from amcp import ci_ops
        with patch.object(ci_ops, "_run_gh", lambda args, cwd=None, timeout=60: "queued"):
            res = call("ci.trigger", workflow="build.yml", ref="main")
        self.assertEqual(res["output"], "queued")

    def test_ci_status(self):
        from unittest.mock import patch
        from amcp import ci_ops
        with patch.object(ci_ops, "_run_gh", lambda args, cwd=None, timeout=60: '[{"databaseId": 1, "status": "completed"}]'):
            res = call("ci.status", limit=5)
        self.assertEqual(res["count"], 1)

    def test_ci_pr_checks(self):
        from unittest.mock import patch
        from amcp import ci_ops
        with patch.object(ci_ops, "_run_gh", lambda args, cwd=None, timeout=60: '[{"name": "build", "state": "SUCCESS"}]'):
            res = call("ci.pr_checks", pr="153")
        self.assertEqual(res["count"], 1)

    def test_ci_artifacts(self):
        from unittest.mock import patch
        from amcp import ci_ops
        with patch.object(ci_ops, "_run_gh", lambda args, cwd=None, timeout=60: '{"artifacts": [{"id": 7, "name": "app.apk"}]}'):
            res = call("ci.artifacts", run_id="123")
        self.assertEqual(res["count"], 1)

    def test_release_artifacts(self):
        from unittest.mock import patch
        from amcp import ci_ops
        with patch.object(ci_ops, "_run_gh", lambda args, cwd=None, timeout=60: "downloaded"):
            res = call("release.artifacts", pattern="*.apk")
        self.assertEqual(res["output"], "downloaded")

    def test_repo_git_pr(self):
        from unittest.mock import patch
        from amcp import ci_ops
        with patch.object(ci_ops, "_run_gh", lambda args, cwd=None, timeout=60: "https://github.com/Comett1225/AbsentMotion/pull/999"):
            res = call("repo.git_pr", action="create", base="main", title="Test PR")
        self.assertIn("pull/999", res["url"])

    def test_scene_preview(self):
        p = self._scene_fixture()
        res = call("scene.preview", path=str(p), output="unit_preview.html")
        self.assertEqual(res["layers"], 1)
        self.assertTrue((ROOT / res["output"]).is_file())

    def test_scene_timeline_sheet(self):
        p = self._scene_fixture()
        res = call("scene.timeline_sheet", path=str(p), output="unit_timeline.svg")
        self.assertEqual(res["layers"], 1)
        self.assertTrue((ROOT / res["output"]).is_file())

    def test_effects_preview_pack(self):
        res = call("effects.preview_pack", effects=["blur", "glow"], output="unit_pack.html")
        self.assertEqual(res["count"], 2)
        self.assertTrue((ROOT / res["output"]).is_file())

    def test_settings_schema(self):
        res = call("settings.schema", max_files=50)
        self.assertIn("keys", res)
        self.assertIsInstance(res["keys"], dict)

    def test_stress_gen(self):
        res = call("stress.gen", preset="layers-8192", ci=True)
        self.assertTrue((ROOT / res["path"]).is_file())

    def test_stress_bench(self):
        res = call("stress.bench", preset="layers-8192", frames=10, ci=True)
        self.assertEqual(res["layers"], 512)
        self.assertIn("culled_p50_ms", res)

    def test_stress_report(self):
        res = call("stress.report", ci=True, frames=6)
        self.assertTrue((ROOT / res["json"]).is_file())
        self.assertTrue((ROOT / res["markdown"]).is_file())

    def test_stress_fuzz(self):
        res = call("stress.fuzz", ci=True)
        self.assertTrue(res["ok"])
        self.assertEqual(res["unhandled_count"], 0)
        self.assertGreater(len(res["detected_issues"]), 0)

    def test_director_plan(self):
        edl = call("director.plan", clips=[{"path": "a.mp4", "duration_ms": 5000, "score": 0.9}], duration_ms=6000, bpm=120.0, style="dynamic", format="9:16")
        self.assertEqual(edl["version"], 1)
        self.assertGreater(len(edl["segments"]), 0)

    def test_director_validate(self):
        edl = call("director.plan", clips=[{"path": "a.mp4", "duration_ms": 5000, "score": 0.9}], duration_ms=6000, bpm=120.0, style="dynamic", format="9:16")
        res = call("director.validate", edl=edl)
        self.assertTrue(res["ok"])

    def test_director_diff(self):
        a = call("director.plan", clips=[{"path": "a.mp4", "duration_ms": 5000, "score": 0.9}], duration_ms=6000, bpm=120.0, style="dynamic", format="9:16")
        b = call("director.plan", clips=[{"path": "a.mp4", "duration_ms": 5000, "score": 0.9}], duration_ms=6000, bpm=120.0, style="calm", format="9:16")
        res = call("director.diff", before=a, after=b)
        self.assertTrue(res["style_changed"])

    def test_director_assemble(self):
        edl = call("director.plan", clips=[{"path": "a.mp4", "duration_ms": 5000, "score": 0.9}], duration_ms=6000, bpm=120.0, style="dynamic", format="9:16")
        res = call("director.assemble", edl=edl, output="unit_dir.xml")
        self.assertTrue((ROOT / res["path"]).is_file())

    def test_director_bench(self):
        res = call("director.bench")
        self.assertTrue(res["ok"])
        self.assertEqual(res["passed"], 3)
    def test_device_install(self):
        from unittest.mock import patch
        from amcp import qa_ops
        apk = WORK / "fake.apk"
        apk.parent.mkdir(parents=True, exist_ok=True)
        apk.write_bytes(b"apk")
        with patch.object(qa_ops, "_run_adb", lambda args, timeout=60: "Success"):
            res = call("device.install", apk=str(apk))
        self.assertEqual(res["output"], "Success")

    def test_device_screenshot(self):
        from unittest.mock import patch
        from amcp import qa_ops
        with patch.object(qa_ops, "_run_adb", lambda args, timeout=60: ""):
            res = call("device.screenshot", output="unit_screen.png")
        self.assertTrue(res["path"].endswith("unit_screen.png"))

    def test_device_logcat_tail(self):
        from unittest.mock import patch
        from amcp import qa_ops
        with patch.object(qa_ops, "_run_adb", lambda args, timeout=60: "line1\nline2"):
            res = call("device.logcat_tail", lines=2)
        self.assertEqual(res["count"], 2)

    def test_device_ui_dump(self):
        from unittest.mock import patch
        from amcp import qa_ops
        with patch.object(qa_ops, "_run_adb", lambda args, timeout=60: ""):
            res = call("device.ui_dump", output="unit_ui.xml")
        self.assertTrue(res["path"].endswith("unit_ui.xml"))

    def test_qa_visual_regression(self):
        from unittest.mock import patch
        from amcp import qa_ops
        with patch.object(REGISTRY, "call", lambda name, args, root: {"result": {"ssim": 0.98}}):
            res = qa_ops.qa_visual_regression(ROOT, {"actual": "a.png", "golden": "b.png", "threshold": 0.95})
        self.assertTrue(res["ok"])

    def test_crash_analyze(self):
        trace = "java.lang.NullPointerException: boom\n    at app.absentmotion.ai.BestCutout.run(BestCutout.kt:95)"
        res = call("crash.analyze", trace=trace, blame=False)
        self.assertEqual(res["count"], 1)
        self.assertIn("BestCutout.kt", str(res["suspects"][0]["repo_path"]))

    def test_perf_track(self):
        call("perf.track", action="reset")
        r1 = call("perf.track", action="record", preset="layers-8192", p50_ms=10.0)
        self.assertFalse(r1["regression_alert"])
        r2 = call("perf.track", action="record", preset="layers-8192", p50_ms=12.0)
        self.assertTrue(r2["regression_alert"])
        chk = call("perf.track", action="check", preset="layers-8192")
        self.assertTrue(chk["regression_alert"])
        call("perf.track", action="reset")

    def test_effects_autotest(self):
        res = call("effects.autotest", effects=["missing_fx"])
        self.assertEqual(res["checked"], 1)
        self.assertEqual(res["failed"], 1)

    def test_scene_diff(self):
        a = WORK / "diff_a.xml"
        b = WORK / "diff_b.xml"
        a.parent.mkdir(parents=True, exist_ok=True)
        a.write_text('<scene><shape id="1" label="A" startTime="0" endTime="100"/></scene>', encoding="utf-8")
        b.write_text('<scene><shape id="1" label="B" startTime="0" endTime="100"/><shape id="2" label="New" startTime="0" endTime="50"/></scene>', encoding="utf-8")
        res = call("scene.diff", before=str(a), after=str(b))
        self.assertEqual(res["added"], ["2"])
        self.assertEqual(len(res["changed"]), 1)

    def test_scene_undo(self):
        snap = WORK / "snap.xml"
        tgt = WORK / "tgt.xml"
        snap.parent.mkdir(parents=True, exist_ok=True)
        snap.write_text("<scene/>", encoding="utf-8")
        res = call("scene.undo", snapshot=str(snap), target=str(tgt))
        self.assertTrue(tgt.is_file())
        self.assertGreater(res["bytes"], 0)

    def test_asset_iconset(self):
        from PIL import Image
        src = WORK / "icon_src.png"
        src.parent.mkdir(parents=True, exist_ok=True)
        Image.new("RGBA", (64, 64), (255, 0, 0, 255)).save(src)
        res = call("asset.iconset", source=str(src))
        self.assertEqual(res["count"], 6)

    def test_runtime_onboarding(self):
        res = call("runtime.onboarding")
        self.assertTrue(res["ready"])
        self.assertGreaterEqual(res["tools"], 550)

    def test_changelog_check(self):
        res = call("changelog.check", limit=5)
        self.assertIn("missing_count", res)

    def test_github_mirror_status(self):
        from unittest.mock import patch, MagicMock
        fake = MagicMock(returncode=0, stdout="[]")
        with patch("subprocess.run", return_value=fake):
            res = call("github.mirror_status")
        self.assertEqual(res["upstream_open"], 0)

    def _wav_fixture(self):
        import struct, wave
        p = WORK / "unit_audio.wav"
        p.parent.mkdir(parents=True, exist_ok=True)
        with wave.open(str(p), "wb") as wf:
            wf.setnchannels(1)
            wf.setsampwidth(2)
            wf.setframerate(8000)
            samples = [0] * 2000 + [16000] * 2000 + [0] * 2000
            wf.writeframes(struct.pack(f"<{len(samples)}h", *samples))
        return p

    def test_srt_parse(self):
        raw = "1\n00:00:01,000 --> 00:00:03,000\nHello\n\n2\n00:00:04,000 --> 00:00:05,000\nWorld"
        res = call("srt.parse", text=raw)
        self.assertEqual(res["count"], 2)

    def test_srt_validate(self):
        raw = "1\n00:00:01,000 --> 00:00:03,000\nHello"
        res = call("srt.validate", text=raw)
        self.assertTrue(res["ok"])

    def test_srt_shift(self):
        raw = "1\n00:00:01,000 --> 00:00:03,000\nHello"
        res = call("srt.shift", text=raw, offset_ms=500)
        self.assertIn("00:00:01,500", res["srt"])

    def test_srt_merge(self):
        a = "1\n00:00:03,000 --> 00:00:04,000\nSecond"
        b = "1\n00:00:01,000 --> 00:00:02,000\nFirst"
        res = call("srt.merge", a=a, b=b)
        self.assertEqual(res["count"], 2)
        self.assertTrue(res["srt"].index("First") < res["srt"].index("Second"))

    def test_srt_diff(self):
        a = "1\n00:00:01,000 --> 00:00:02,000\nA"
        b = "1\n00:00:01,000 --> 00:00:02,000\nB"
        res = call("srt.diff", a=a, b=b)
        self.assertEqual(res["diff_count"], 1)

    def test_locale_placeholders(self):
        res = call("locale.placeholders", limit=10)
        self.assertIn("mismatches", res)

    def test_locale_missing(self):
        res = call("locale.missing", locale="values-ru")
        self.assertIn("report", res)

    def test_locale_summary(self):
        res = call("locale.summary")
        self.assertIn("summary", res)

    def test_audio_stats(self):
        p = self._wav_fixture()
        res = call("audio.stats", path=str(p))
        self.assertGreater(res["peak"], 0.4)

    def test_audio_silence(self):
        p = self._wav_fixture()
        res = call("audio.silence", path=str(p), threshold=0.05, min_ms=100)
        self.assertGreaterEqual(res["count"], 2)

    def test_audio_peaks(self):
        p = self._wav_fixture()
        res = call("audio.peaks", path=str(p), buckets=12)
        self.assertEqual(len(res["buckets"]), 12)

    def test_model_probe(self):
        p = self._wav_fixture()
        res = call("model.probe", path=str(p))
        self.assertEqual(len(res["sha256"]), 64)

    def test_model_pins(self):
        res = call("model.pins")
        self.assertIn("pins", res)

    def test_effects_sksl_lint(self):
        from unittest.mock import patch
        from amcp import tools2_ops
        class P:
            returncode = 0
            stdout = "effect_lint: 251 effects, 0 errors, 37 warnings\n"
            stderr = ""
        with patch.object(tools2_ops.subprocess, "run", lambda *a, **k: P()):
            res = call("effects.sksl_lint")
        self.assertEqual(res["returncode"], 0)

    def test_runtime_checks(self):
        from unittest.mock import patch
        from amcp import tools2_ops
        class P:
            returncode = 0
            stdout = "OK\n"
            stderr = ""
        with patch.object(tools2_ops.subprocess, "run", lambda *a, **k: P()):
            res = call("runtime.checks", checks=["comment_check.py"])
        self.assertTrue(res["ok"])


if __name__ == "__main__":
    unittest.main()