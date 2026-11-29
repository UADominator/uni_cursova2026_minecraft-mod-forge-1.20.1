"""A stereo camera rig: two identical pinhole cameras, the right one `baseline` meters
to the right of the left one. The left camera is the rig root and the right camera is
its child, so moving the left camera (also in walk mode) moves the rig. Renders photo
pairs and sends them to the points visualiser API (POST /calibration and POST /frames)."""

import http.client
import json
import math
import os
import random
import threading
import time
import urllib.error
import urllib.request
import uuid

import bpy
from mathutils import Euler, Matrix, Vector

LEFT, RIGHT, BOARD = "StereoLeft", "StereoRight", "StereoChessboard"
SENSOR_WIDTH = 36.0
# Blender is Z-up, the API uses the Minecraft axes (Y-up): rotate -90 degrees around X
TO_API = Matrix.Rotation(math.radians(-90), 4, "X")


def apply_rig(scene):
    s = scene.stereo_rig
    render = scene.render
    render.resolution_x, render.resolution_y, render.resolution_percentage = s.width, s.height, 100
    render.pixel_aspect_x = render.pixel_aspect_y = 1
    render.use_border = False
    right = bpy.data.objects.get(RIGHT)
    if right is not None:
        right.location = (s.baseline, 0, 0)
        right.rotation_euler = (0, 0, 0)
    for name in (LEFT, RIGHT):
        camera = bpy.data.objects.get(name)
        if camera is None:
            continue
        camera.data.sensor_fit = "HORIZONTAL"
        camera.data.sensor_width = SENSOR_WIDTH
        camera.data.lens = s.focal * SENSOR_WIDTH / s.width
        camera.data.shift_x = camera.data.shift_y = 0


def on_rig_change(settings, context):
    apply_rig(context.scene)


class StereoRigSettings(bpy.types.PropertyGroup):
    baseline: bpy.props.FloatProperty(name="Baseline", description="Distance between the cameras",
                                      default=0.06, min=0.001, unit="LENGTH", update=on_rig_change)
    focal: bpy.props.FloatProperty(name="Focal (px)", description="Focal length in pixels",
                                   default=500, min=1, update=on_rig_change)
    width: bpy.props.IntProperty(name="Width", default=640, min=16, update=on_rig_change)
    height: bpy.props.IntProperty(name="Height", default=480, min=16, update=on_rig_change)
    output_dir: bpy.props.StringProperty(name="Output", default="//stereo/", subtype="DIR_PATH")
    server: bpy.props.StringProperty(name="Server", default="http://localhost:8080")
    send: bpy.props.BoolProperty(name="Send to server", default=True)
    columns: bpy.props.IntProperty(name="Columns", description="Inner corners per row", default=9, min=3)
    rows: bpy.props.IntProperty(name="Rows", description="Inner corners per column", default=6, min=3)
    square: bpy.props.FloatProperty(name="Square", default=0.025, min=0.001, unit="LENGTH")
    # the server accepts 500 multipart parts: 2 per shot and 3 fields
    shots: bpy.props.IntProperty(name="Shots", description="Chessboard photo pairs", default=15, min=3, max=248)
    live_interval: bpy.props.FloatProperty(name="Every", description="Time between live pairs",
                                           default=1.0, min=0.1, unit="TIME_ABSOLUTE")
    fly_speed: bpy.props.FloatProperty(name="Speed", description="Fly speed per second, Ctrl doubles it",
                                       default=5.0, min=0.01, unit="LENGTH")


def render_pair(scene, folder, name):
    apply_rig(scene)
    os.makedirs(folder, exist_ok=True)
    render = scene.render
    image = render.image_settings
    old = scene.camera, render.filepath, image.media_type, image.file_format, image.color_depth
    paths = {}
    try:
        image.media_type = "IMAGE"
        image.file_format = "PNG"
        for side, camera in (("left", LEFT), ("right", RIGHT)):
            scene.camera = bpy.data.objects[camera]
            paths[side] = os.path.join(folder, f"{name}_{side}.png")
            render.filepath = paths[side]
            bpy.ops.render.render(write_still=True)
    finally:
        scene.camera, render.filepath, image.media_type, image.file_format, image.color_depth = old
    return paths


def rig_pose(scene):
    matrix = TO_API @ bpy.data.objects[LEFT].matrix_world
    position, rotation, _ = matrix.decompose()
    return {
        "position": {"x": position.x, "y": position.y, "z": position.z},
        "rotation": {"x": rotation.x, "y": rotation.y, "z": rotation.z, "w": rotation.w},
    }


def post(url, fields, files):
    """Sends a multipart request. `files` holds (name, filename or None, content type, bytes)."""
    if not bpy.app.online_access:
        raise RuntimeError("Online access is off. Turn it on in Preferences > System > Network")
    boundary = uuid.uuid4().hex
    body = bytearray()
    for name, value in fields:
        body += f'--{boundary}\r\nContent-Disposition: form-data; name="{name}"\r\n\r\n{value}\r\n'.encode()
    for name, filename, content_type, data in files:
        disposition = f'form-data; name="{name}"' + (f'; filename="{filename}"' if filename else "")
        body += f"--{boundary}\r\nContent-Disposition: {disposition}\r\nContent-Type: {content_type}\r\n\r\n".encode()
        body += data + b"\r\n"
    body += f"--{boundary}--\r\n".encode()
    try:
        request = urllib.request.Request(url, data=bytes(body), method="POST",
                                         headers={"Content-Type": f"multipart/form-data; boundary={boundary}"})
        with urllib.request.urlopen(request, timeout=600) as response:
            return json.load(response)
    except urllib.error.HTTPError as e:
        raise RuntimeError(f"{url}: HTTP {e.code} {e.read().decode(errors='replace')}") from e
    except urllib.error.URLError as e:
        raise RuntimeError(f"{url}: {e.reason}") from e
    # a bad URL or a non-JSON body (ValueError), a dropped connection or a timeout
    except (ValueError, OSError, http.client.HTTPException) as e:
        raise RuntimeError(f"{url}: {e}") from e


def png(name, path):
    with open(path, "rb") as f:
        return name, os.path.basename(path), "image/png", f.read()


def frames_url(s):
    return s.server.rstrip("/") + "/frames"


def frame_parts(scene, paths):
    pose = json.dumps(rig_pose(scene)).encode()
    return [png("left", paths["left"]), png("right", paths["right"]), ("pose", None, "application/json", pose)]


def emission_material(name, value):
    material = bpy.data.materials.new(name)
    material.diffuse_color = (value, value, value, 1)
    nodes, links = material.node_tree.nodes, material.node_tree.links
    nodes.clear()
    emission = nodes.new("ShaderNodeEmission")
    emission.inputs["Color"].default_value = (value, value, value, 1)
    output = nodes.new("ShaderNodeOutputMaterial")
    links.new(emission.outputs["Emission"], output.inputs["Surface"])
    return material


def make_board(context, columns, rows, square):
    """A chessboard with the given inner corners and a white margin of one square,
    centered on its origin, facing +Z. Emissive, so it needs no light."""
    nx, ny = columns + 3, rows + 3
    x0, y0 = -nx * square / 2, -ny * square / 2
    vertices = [(x0 + i * square, y0 + j * square, 0) for j in range(ny + 1) for i in range(nx + 1)]
    faces, black = [], []
    for j in range(ny):
        for i in range(nx):
            v = j * (nx + 1) + i
            faces.append((v, v + 1, v + nx + 2, v + nx + 1))
            black.append(0 < i < nx - 1 and 0 < j < ny - 1 and (i + j) % 2 == 0)
    mesh = bpy.data.meshes.new(BOARD)
    mesh.from_pydata(vertices, [], faces)
    mesh.materials.append(emission_material(BOARD + "White", 1.0))
    mesh.materials.append(emission_material(BOARD + "Black", 0.0))
    for polygon, is_black in zip(mesh.polygons, black):
        polygon.material_index = int(is_black)
    board = bpy.data.objects.new(BOARD, mesh)
    context.scene.collection.objects.link(board)
    return board


def remove_board(board):
    mesh = board.data
    materials = list(mesh.materials)
    bpy.data.objects.remove(board)
    bpy.data.meshes.remove(mesh)
    for material in materials:
        bpy.data.materials.remove(material)


def place_board(board, s, rng):
    """Puts the board at a random pose where both cameras see all of it."""
    board_width = (s.columns + 3) * s.square
    # the board takes 35-60% of the image width
    distance = board_width * s.focal / (rng.uniform(0.35, 0.6) * s.width)
    room_x = max(0.0, distance * s.width / (2 * s.focal) - board_width / 2 - s.baseline / 2)
    room_y = max(0.0, distance * s.height / (2 * s.focal) - (s.rows + 3) * s.square / 2)
    local = Matrix.Translation((s.baseline / 2 + rng.uniform(-0.6, 0.6) * room_x,
                                rng.uniform(-0.6, 0.6) * room_y, -distance))
    tilt = Euler((math.radians(rng.uniform(-30, 30)), math.radians(rng.uniform(-30, 30)),
                  math.radians(rng.uniform(-15, 15))))
    board.matrix_world = bpy.data.objects[LEFT].matrix_world @ local @ tilt.to_matrix().to_4x4()


def has_rig():
    return all(name in bpy.data.objects for name in (LEFT, RIGHT))


class STEREO_OT_add_rig(bpy.types.Operator):
    bl_idname = "stereo_rig.add"
    bl_label = "Add Stereo Rig"
    bl_description = "Add the rig at the 3D cursor, looking along +Y"
    bl_options = {"REGISTER", "UNDO"}

    @classmethod
    def poll(cls, context):
        return not has_rig()

    def execute(self, context):
        # reuse the camera that is still there, so the names stay LEFT and RIGHT
        left, right = bpy.data.objects.get(LEFT), bpy.data.objects.get(RIGHT)
        if left is None:
            left = bpy.data.objects.new(LEFT, bpy.data.cameras.new(LEFT))
            left.location = context.scene.cursor.location
            left.rotation_euler = (math.radians(90), 0, 0)
            context.collection.objects.link(left)
        if right is None:
            right = bpy.data.objects.new(RIGHT, bpy.data.cameras.new(RIGHT))
            context.collection.objects.link(right)
        right.parent = left
        apply_rig(context.scene)
        context.scene.camera = left
        return {"FINISHED"}


class STEREO_OT_capture(bpy.types.Operator):
    bl_idname = "stereo_rig.capture"
    bl_label = "Capture"
    bl_description = "Render photo pairs and send them to POST /frames"

    animation: bpy.props.BoolProperty(name="Animation", description="Capture every frame of the scene range")

    @classmethod
    def poll(cls, context):
        return has_rig()

    def execute(self, context):
        scene = context.scene
        s = scene.stereo_rig
        # an unsaved file leaves `//` relative, and Blender resolves that against another folder than Python
        folder = os.path.abspath(bpy.path.abspath(s.output_dir))
        frames = range(scene.frame_start, scene.frame_end + 1) if self.animation else [scene.frame_current]
        old_frame = scene.frame_current
        points = 0
        try:
            for frame in frames:
                scene.frame_set(frame)
                paths = render_pair(scene, folder, f"frame_{frame:04d}")
                if s.send:
                    points += post(frames_url(s), [], frame_parts(scene, paths))["points"]
        except RuntimeError as e:
            self.report({"ERROR"}, str(e))
            return {"CANCELLED"}
        finally:
            scene.frame_set(old_frame)
        sent = f", sent {points} points" if s.send else ""
        self.report({"INFO"}, f"Captured {len(frames)} pairs to {folder}{sent}")
        return {"FINISHED"}


class STEREO_OT_calibrate(bpy.types.Operator):
    bl_idname = "stereo_rig.calibrate"
    bl_label = "Calibrate"
    bl_description = "Render chessboard photo pairs and send them to POST /calibration"

    @classmethod
    def poll(cls, context):
        return has_rig()

    def execute(self, context):
        scene = context.scene
        s = scene.stereo_rig
        if s.columns % 2 == s.rows % 2:
            self.report({"ERROR"}, "One board side must have an odd and the other an even number of inner corners")
            return {"CANCELLED"}
        folder = os.path.join(os.path.abspath(bpy.path.abspath(s.output_dir)), "calibration")
        # fixed seed: the same settings give the same photos
        rng = random.Random(0)
        board = make_board(context, s.columns, s.rows, s.square)
        pairs = []
        try:
            for i in range(s.shots):
                place_board(board, s, rng)
                pairs.append(render_pair(scene, folder, f"board_{i:02d}"))
        except RuntimeError as e:
            self.report({"ERROR"}, str(e))
            return {"CANCELLED"}
        finally:
            remove_board(board)
        if not s.send:
            self.report({"INFO"}, f"Rendered {len(pairs)} chessboard pairs to {folder}")
            return {"FINISHED"}
        try:
            result = post(s.server.rstrip("/") + "/calibration",
                          [("columns", s.columns), ("rows", s.rows), ("squareSize", s.square)],
                          [png("left", p["left"]) for p in pairs] + [png("right", p["right"]) for p in pairs])
        except RuntimeError as e:
            self.report({"ERROR"}, str(e))
            return {"CANCELLED"}
        baseline = math.sqrt(sum(t * t for t in result["translation"]))
        self.report({"INFO"}, f"Calibrated: RMS {result['rmsError']:.3f} px, baseline {baseline:.4f} m")
        return {"FINISHED"}


def view3d_poll(context):
    return has_rig() and context.area is not None and context.area.type == "VIEW_3D"


def window_region(area):
    return next(region for region in area.regions if region.type == "WINDOW")


class STEREO_OT_preview(bpy.types.Operator):
    bl_idname = "stereo_rig.preview"
    bl_label = "Preview"
    bl_description = "Open a window with live views of the left and right cameras"

    @classmethod
    def poll(cls, context):
        return view3d_poll(context)

    def invoke(self, context, event):
        windows = context.window_manager.windows
        before = {window.as_pointer() for window in windows}
        bpy.ops.screen.area_dupli("INVOKE_DEFAULT")
        window = next((w for w in windows if w.as_pointer() not in before), None)
        if window is None:
            self.report({"ERROR"}, "Cannot open the preview window")
            return {"CANCELLED"}
        with context.temp_override(window=window, screen=window.screen, area=window.screen.areas[0]):
            bpy.ops.screen.area_split(direction="VERTICAL", factor=0.5)
        for area, camera in zip(sorted(window.screen.areas, key=lambda a: a.x), (LEFT, RIGHT)):
            space = area.spaces.active
            space.use_local_camera = True
            space.camera = bpy.data.objects[camera]
            space.region_3d.view_perspective = "CAMERA"
            space.shading.type = "RENDERED"
            space.overlay.show_overlays = False
            space.show_gizmo = False
            space.show_region_ui = space.show_region_toolbar = space.show_region_header = False
            with context.temp_override(window=window, area=area, region=window_region(area)):
                bpy.ops.view3d.view_center_camera()
        with context.temp_override(window=window, area=window.screen.areas[0]):
            bpy.ops.stereo_rig.preview_lock("INVOKE_DEFAULT")
        return {"FINISHED"}


# events the preview window still gets: they do not move the view
PREVIEW_PASS = {"MOUSEMOVE", "INBETWEEN_MOUSEMOVE", "WINDOW_DEACTIVATE", "NONE"}


class STEREO_OT_preview_lock(bpy.types.Operator):
    """Eats the input in the preview window, so the views stay on the cameras."""
    bl_idname = "stereo_rig.preview_lock"
    bl_label = "Lock Preview"
    bl_options = {"INTERNAL"}

    def invoke(self, context, event):
        context.window_manager.modal_handler_add(self)
        return {"RUNNING_MODAL"}

    def modal(self, context, event):
        if event.type in PREVIEW_PASS or event.type.startswith("TIMER"):
            return {"PASS_THROUGH"}
        return {"RUNNING_MODAL"}


# radians per pixel of mouse movement
LOOK_SENSITIVITY = 0.0025
SHIFT = {"LEFT_SHIFT", "RIGHT_SHIFT"}
CTRL = {"LEFT_CTRL", "RIGHT_CTRL"}
FLY_KEYS = {"W", "A", "S", "D", "SPACE"} | SHIFT | CTRL
fly = {"running": False, "stop": False}


class STEREO_OT_fly(bpy.types.Operator):
    bl_idname = "stereo_rig.fly"
    bl_label = "Fly"
    bl_description = ("Fly the rig as in Minecraft creative mode: WASD, Space up, Shift down, Ctrl faster, "
                      "mouse to look. Alt frees the mouse, a click in the viewport takes it back. "
                      "Press again or Esc to stop")

    @classmethod
    def poll(cls, context):
        return fly["running"] or view3d_poll(context)

    def invoke(self, context, event):
        if fly["running"]:
            fly["stop"] = True
            return {"FINISHED"}
        context.scene.camera = bpy.data.objects[LEFT]
        self.window = context.window
        self.area = context.area
        self.region = window_region(self.area)
        self.pointers = self.area.as_pointer(), self.region.as_pointer()
        self.keys = set()
        self.captured = False
        self.capture(True)
        self.last = time.perf_counter()
        self.timer = context.window_manager.event_timer_add(1 / 60, window=self.window)
        context.window_manager.modal_handler_add(self)
        fly.update(running=True, stop=False)
        redraw()
        return {"RUNNING_MODAL"}

    def capture(self, on):
        self.captured = on
        self.keys.clear()
        if on:
            # read from the camera on every capture, as an undo while the mouse was free can rotate it
            camera = bpy.data.objects[LEFT]
            # yaw and pitch from the camera view direction: pitch 0 looks down, pi looks up
            forward = camera.matrix_world.to_3x3() @ Vector((0, 0, -1))
            self.yaw = math.atan2(-forward.x, forward.y)
            self.pitch = math.acos(max(-1.0, min(1.0, -forward.z)))
            camera.rotation_mode = "XYZ"
            self.skip_move = True
            self.area.spaces.active.region_3d.view_perspective = "CAMERA"
            # undo any zoom or pan of the camera view made while the mouse was free
            with bpy.context.temp_override(window=self.window, area=self.area, region=self.region):
                bpy.ops.view3d.view_center_camera()
            self.center = (self.region.x + self.region.width // 2, self.region.y + self.region.height // 2)
            self.window.cursor_modal_set("NONE")
            self.window.cursor_warp(*self.center)
        else:
            self.window.cursor_modal_restore()
            self.sync_view()

    def sync_view(self):
        """Puts the free view of the viewport at the camera with the same field of view,
        so leaving the camera view does not jump."""
        camera = bpy.data.objects.get(LEFT)
        if camera is not None:
            space = self.area.spaces.active
            space.region_3d.view_matrix = camera.matrix_world.inverted()
            # a perspective viewport draws as a camera with half its lens (measured in Blender 5.3)
            space.lens = camera.data.lens * 2

    def in_viewport(self, event):
        def inside(r):
            return r.x <= event.mouse_x < r.x + r.width and r.y <= event.mouse_y < r.y + r.height

        # with region overlap, the sidebar, toolbar and header lie on top of the viewport region
        return inside(self.region) and not any(inside(r) for r in self.area.regions if r.type != "WINDOW")

    def view_alive(self):
        """False once the viewport is closed, joined or turned into another editor while the mouse is free.
        Compares pointers only: reading a freed area or region can crash Blender."""
        area, region = self.pointers
        return (any(a.as_pointer() == area for screen in bpy.data.screens for a in screen.areas)
                and any(r.as_pointer() == region for r in self.area.regions))

    def modal(self, context, event):
        if fly["stop"] or not has_rig() or not self.view_alive():
            return self.finish(context)
        kind, value = event.type, event.value
        if kind == "TIMER":
            self.move(context.scene)
            return {"PASS_THROUGH"}
        if kind == "WINDOW_DEACTIVATE":
            if self.captured:
                self.capture(False)
            return {"PASS_THROUGH"}
        if not self.captured:
            if kind == "LEFTMOUSE" and value == "PRESS" and self.in_viewport(event):
                self.capture(True)
                return {"RUNNING_MODAL"}
            return {"PASS_THROUGH"}
        if kind in {"LEFT_ALT", "RIGHT_ALT"} and value == "PRESS":
            self.capture(False)
        elif kind == "ESC" and value == "PRESS":
            return self.finish(context)
        elif kind == "MOUSEMOVE":
            dx, dy = event.mouse_x - self.center[0], event.mouse_y - self.center[1]
            if self.skip_move:
                # the first move after a capture can still carry the cursor position from before the warp
                self.skip_move = False
                self.window.cursor_warp(*self.center)
            elif dx or dy:
                self.yaw -= dx * LOOK_SENSITIVITY
                self.pitch = max(0.01, min(math.pi - 0.01, self.pitch + dy * LOOK_SENSITIVITY))
                bpy.data.objects[LEFT].rotation_euler = (self.pitch, 0, self.yaw)
                self.window.cursor_warp(*self.center)
                redraw()
        elif kind in FLY_KEYS:
            if value == "PRESS":
                self.keys.add(kind)
            elif value == "RELEASE":
                self.keys.discard(kind)
        # while the mouse is captured, nothing else gets the input
        return {"RUNNING_MODAL"}

    def move(self, scene):
        now = time.perf_counter()
        # a long frame (a live render) must not throw the rig far away
        dt = min(now - self.last, 0.1)
        self.last = now
        keys = self.keys
        if not keys:
            return
        forward = ("W" in keys) - ("S" in keys)
        side = ("D" in keys) - ("A" in keys)
        direction = (Vector((-math.sin(self.yaw), math.cos(self.yaw), 0)) * forward
                     + Vector((math.cos(self.yaw), math.sin(self.yaw), 0)) * side)
        if direction.length:
            direction.normalize()
        direction.z = ("SPACE" in keys) - bool(keys & SHIFT)
        speed = scene.stereo_rig.fly_speed * (2 if keys & CTRL else 1)
        bpy.data.objects[LEFT].location += direction * speed * dt
        redraw()

    def finish(self, context):
        if self.captured:
            self.window.cursor_modal_restore()
            self.sync_view()
        self.cancel(context)
        return {"FINISHED"}

    def cancel(self, context):
        context.window_manager.event_timer_remove(self.timer)
        fly.update(running=False, stop=False)
        redraw()


# Live capture renders in a timer, so it keeps working while the rig flies.
# The upload runs in a thread, so the viewport does not freeze on the network.
live = {"on": False, "count": 0, "upload": None, "status": ""}


def redraw():
    for window in bpy.context.window_manager.windows:
        for area in window.screen.areas:
            if area.type == "VIEW_3D":
                area.tag_redraw()


def upload(url, parts, number):
    try:
        live["status"] = f"Pair {number}: {post(url, [], parts)['points']} points"
    except RuntimeError as e:
        live["status"] = str(e)


def live_tick():
    if not live["on"] or not has_rig():
        live["on"] = False
        redraw()
        return None
    window = bpy.context.window_manager.windows[0]
    scene = window.scene
    s = scene.stereo_rig
    if live["upload"] is None or not live["upload"].is_alive():
        live["count"] += 1
        number = live["count"]
        try:
            with bpy.context.temp_override(window=window):
                paths = render_pair(scene, os.path.join(os.path.abspath(bpy.path.abspath(s.output_dir)), "live"),
                                    f"live_{number:05d}")
            if s.send:
                live["upload"] = threading.Thread(target=upload, daemon=True,
                                                  args=(frames_url(s), frame_parts(scene, paths), number))
                live["upload"].start()
            else:
                live["status"] = f"Pair {number} rendered"
        except (RuntimeError, OSError) as e:
            live["on"] = False
            live["status"] = str(e)
            redraw()
            return None
    redraw()
    return s.live_interval


class STEREO_OT_live(bpy.types.Operator):
    bl_idname = "stereo_rig.live"
    bl_label = "Live"
    bl_description = "Render a pair and send it to POST /frames at a fixed interval. Press again to stop"

    @classmethod
    def poll(cls, context):
        return has_rig()

    def execute(self, context):
        live["on"] = not live["on"]
        if live["on"] and not bpy.app.timers.is_registered(live_tick):
            live["status"] = ""
            # persistent: a file load must not stop the timer while `live["on"]` stays True
            bpy.app.timers.register(live_tick, persistent=True)
        return {"FINISHED"}


class STEREO_PT_panel(bpy.types.Panel):
    bl_label = "Stereo Rig"
    bl_space_type = "VIEW_3D"
    bl_region_type = "UI"
    bl_category = "Stereo"

    def draw(self, context):
        layout = self.layout
        if not has_rig():
            layout.operator(STEREO_OT_add_rig.bl_idname, icon="ADD")
            return
        layout.operator(STEREO_OT_calibrate.bl_idname, icon="MESH_GRID")
        row = layout.row(align=True)
        row.operator(STEREO_OT_capture.bl_idname, text="Frame", icon="RENDER_STILL").animation = False
        row.operator(STEREO_OT_capture.bl_idname, text="Animation", icon="RENDER_ANIMATION").animation = True
        layout.operator(STEREO_OT_preview.bl_idname, icon="WINDOW")
        row = layout.row(align=True)
        row.operator(STEREO_OT_fly.bl_idname, icon="VIEW_CAMERA", depress=fly["running"])
        row.prop(context.scene.stereo_rig, "fly_speed")
        row = layout.row(align=True)
        row.operator(STEREO_OT_live.bl_idname, icon="REC", depress=live["on"])
        row.prop(context.scene.stereo_rig, "live_interval")
        if live["status"]:
            layout.label(text=live["status"])


class SettingsPanel:
    bl_space_type = "VIEW_3D"
    bl_region_type = "UI"
    bl_category = "Stereo"
    bl_parent_id = "STEREO_PT_panel"
    bl_options = {"DEFAULT_CLOSED"}
    fields = ()

    def draw(self, context):
        s = context.scene.stereo_rig
        layout = self.layout
        layout.use_property_split = True
        layout.use_property_decorate = False
        column = layout.column(align=True)
        for name in self.fields:
            column.prop(s, name)


class STEREO_PT_camera(SettingsPanel, bpy.types.Panel):
    bl_label = "Camera"
    fields = ("baseline", "focal", "width", "height")


class STEREO_PT_calibration(SettingsPanel, bpy.types.Panel):
    bl_label = "Chessboard"
    fields = ("columns", "rows", "square", "shots")


class STEREO_PT_output(SettingsPanel, bpy.types.Panel):
    bl_label = "Output"

    def draw(self, context):
        s = context.scene.stereo_rig
        layout = self.layout
        layout.use_property_split = True
        layout.use_property_decorate = False
        layout.prop(s, "output_dir")
        layout.prop(s, "send")
        row = layout.row()
        row.active = s.send
        row.prop(s, "server")


classes = (StereoRigSettings, STEREO_OT_add_rig, STEREO_OT_capture, STEREO_OT_calibrate,
           STEREO_OT_preview, STEREO_OT_preview_lock, STEREO_OT_fly, STEREO_OT_live,
           STEREO_PT_panel, STEREO_PT_camera, STEREO_PT_calibration, STEREO_PT_output)


def register():
    for cls in classes:
        bpy.utils.register_class(cls)
    bpy.types.Scene.stereo_rig = bpy.props.PointerProperty(type=StereoRigSettings)


def unregister():
    live["on"] = False
    if bpy.app.timers.is_registered(live_tick):
        bpy.app.timers.unregister(live_tick)
    del bpy.types.Scene.stereo_rig
    for cls in reversed(classes):
        bpy.utils.unregister_class(cls)
