package dev.skye.orcahandy.app.slicer.gl

import android.opengl.GLES30
import android.util.Log

/**
 * The 3D view's shaders (GLSL ES 3.00). The lit one copies OrcaSlicer's `gouraud_light` lighting:
 * two directional lights in camera space, ambient 0.3, so objects shade the way they do in Orca.
 */
internal object GlPrograms {
    private const val TAG = "OrcaSlicer3D"

    const val LIT_VS = """#version 300 es
uniform mat4 u_mvp;
uniform mat4 u_mv;
layout(location = 0) in vec3 a_pos;
out vec3 v_p;
void main() {
    v_p = (u_mv * vec4(a_pos, 1.0)).xyz;
    gl_Position = u_mvp * vec4(a_pos, 1.0);
}"""

    const val LIT_FS = """#version 300 es
precision highp float;
uniform vec4 u_color;
uniform float u_picture;                 // 1: lit as MeshPicture lights it, for a model that has just left its picture
in vec3 v_p;
out vec4 frag;
const vec3 LAMP = vec3(-0.2934, 0.4611, 0.8384);
const vec3 TOP = vec3(-0.4574957, 0.4574957, 0.7624929);
const vec3 FRONT = vec3(0.6985074, 0.1397015, 0.6985074);
void main() {
    // The triangle's own normal, from its slope on the screen: so its corners can be shared with its neighbours.
    vec3 n = normalize(cross(dFdx(v_p), dFdy(v_p))) * (gl_FrontFacing ? 1.0 : -1.0);
    // Orca's intensity correction 0.6: top diffuse 0.8, specular 0.125, front diffuse 0.3.
    float top = max(dot(n, TOP), 0.0);
    float light = 0.3 + top * 0.48 + max(dot(n, FRONT), 0.0) * 0.18;
    float shine = 0.075 * pow(max(dot(-normalize(v_p), reflect(-TOP, n)), 0.0), 20.0);
    vec3 here = vec3(shine) + u_color.rgb * light;
    if (u_picture > 0.0) here = mix(here, u_color.rgb * min(0.28 + 0.52 * abs(dot(n, LAMP)) + 0.2 * abs(n.z), 1.0), u_picture);
    frag = vec4(here, u_color.a);
}"""

    /** One colour, no light: what's picked, into the outline's mask. */
    const val FLAT_VS = """#version 300 es
uniform mat4 u_mvp;
layout(location = 0) in vec3 a_pos;
void main() { gl_Position = u_mvp * vec4(a_pos, 1.0); }"""

    const val FLAT_FS = """#version 300 es
precision mediump float;
uniform vec4 u_color;
out vec4 frag;
void main() { frag = u_color; }"""

    /** The outline: where the mask is empty but something picked is within `u_reach` of it. A triangle over the whole view. */
    const val EDGE_VS = """#version 300 es
out vec2 v_uv;
void main() {
    vec2 p = vec2(gl_VertexID == 1 ? 3.0 : -1.0, gl_VertexID == 2 ? 3.0 : -1.0);
    v_uv = p * 0.5 + 0.5;
    gl_Position = vec4(p, 0.0, 1.0);
}"""

    const val EDGE_FS = """#version 300 es
precision mediump float;
uniform sampler2D u_mask;
uniform highp vec2 u_reach;              // the border's width, in parts of the view
uniform vec4 u_color;
in highp vec2 v_uv;
out vec4 frag;
void main() {
    float here = texture(u_mask, v_uv).r;
    if (here > 0.99) discard;
    vec2 d = u_reach * 0.7071;
    float near = max(
        max(max(texture(u_mask, v_uv + vec2(u_reach.x, 0.0)).r, texture(u_mask, v_uv - vec2(u_reach.x, 0.0)).r),
            max(texture(u_mask, v_uv + vec2(0.0, u_reach.y)).r, texture(u_mask, v_uv - vec2(0.0, u_reach.y)).r)),
        max(max(texture(u_mask, v_uv + d).r, texture(u_mask, v_uv - d).r),
            max(texture(u_mask, v_uv + vec2(d.x, -d.y)).r, texture(u_mask, v_uv + vec2(-d.x, d.y)).r)));
    float a = smoothstep(0.35, 0.85, near) * (1.0 - smoothstep(0.3, 0.9, here));
    if (a <= 0.0) discard;
    frag = vec4(u_color.rgb, u_color.a * a);
}"""

    /** Lines and plain triangles with a colour per vertex: grid, handles, hatching. */
    const val COLOR_VS = """#version 300 es
uniform mat4 u_mvp;
layout(location = 0) in vec3 a_pos;
layout(location = 2) in vec4 a_col;
out vec4 v_col;
void main() { v_col = a_col; gl_Position = u_mvp * vec4(a_pos, 1.0); }"""

    const val COLOR_FS = """#version 300 es
precision mediump float;
uniform float u_alpha;
in vec4 v_col;
out vec4 frag;
void main() { frag = vec4(v_col.rgb, v_col.a * u_alpha); }"""

    /**
     * Toolpaths: one instance per move, a box from the previous point to this one, `width` wide and
     * `height` tall, lit like Orca's preview. Instance data: PreviewPaths' 16 bytes.
     */
    const val PATH_VS = """#version 300 es
uniform mat4 u_mvp;
uniform mat4 u_mv;
uniform mat3 u_nrm;
uniform vec3 u_min;                      // the box the places are parts of
uniform vec3 u_size;
uniform vec3 u_eye;
uniform vec3 u_palette[32];              // a colour per role
uniform int u_hidden;                    // bit per role hidden in the legend
layout(location = 0) in vec3 a_corner;   // x: 0 at start, 1 at end; y: 1 on the side that's seen, z: 1 on the face that's seen
layout(location = 3) in vec4 i_from;     // and the width (PreviewPaths)
layout(location = 4) in vec4 i_to;       // and the role with the height
out vec2 v_int;
out vec4 v_col;
const vec3 TOP = vec3(-0.4574957, 0.4574957, 0.7624929);
const vec3 FRONT = vec3(0.6985074, 0.1397015, 0.6985074);
void main() {
    float tag = floor(i_to.w * 65535.0 + 0.5);
    int role = int(tag / 2048.0);
    if (((u_hidden >> role) & 1) == 1) {
        v_int = vec2(0.0); v_col = vec4(0.0);
        gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
        return;
    }
    vec3 from = u_min + i_from.xyz * u_size;
    vec3 to = u_min + i_to.xyz * u_size;
    vec3 d = to - from;
    float len = length(d.xy);
    vec3 along = len > 1e-5 ? vec3(d.xy / len, 0.0) : vec3(1.0, 0.0, 0.0);
    vec3 side = vec3(-along.y, along.x, 0.0);
    vec3 up = vec3(0.0, 0.0, 1.0);
    float halfW = max(i_from.w * 4.0, 0.05) * 0.5;
    float halfH = max((tag - float(role) * 2048.0) / 500.0, 0.05) * 0.5;
    // Of a box's four long sides two face the eye at most: only those are drawn.
    vec3 corner = vec3(a_corner.x,
        a_corner.y * (dot(side.xy, u_eye.xy - from.xy) >= 0.0 ? 1.0 : -1.0),
        a_corner.z * (u_eye.z >= from.z - halfH ? 1.0 : -1.0));
    // Extend each end by half a width so corners join, the way Orca's preview closes its segments.
    vec3 base = mix(from, to, corner.x) + along * (corner.x * 2.0 - 1.0) * halfW * 0.5;
    vec3 pos = base + side * corner.y * halfW + up * (corner.z * halfH - halfH);
    vec3 nrm = normalize(side * corner.y + up * corner.z * 1.4);
    vec3 n = normalize(u_nrm * nrm);
    vec4 p = u_mv * vec4(pos, 1.0);
    float top = max(dot(n, TOP), 0.0);
    v_int.x = 0.3 + top * 0.48 + max(dot(n, FRONT), 0.0) * 0.18;
    v_int.y = 0.075 * pow(max(dot(-normalize(p.xyz), reflect(-TOP, n)), 0.0), 20.0);
    v_col = vec4(u_palette[role], 1.0);
    gl_Position = u_mvp * vec4(pos, 1.0);
}"""

    const val PATH_FS = """#version 300 es
precision mediump float;
in vec2 v_int;
in vec4 v_col;
out vec4 frag;
void main() { frag = vec4(vec3(v_int.y) + v_col.rgb * v_int.x, v_col.a); }"""

    fun build(vs: String, fs: String): Int {
        val v = compile(GLES30.GL_VERTEX_SHADER, vs)
        val f = compile(GLES30.GL_FRAGMENT_SHADER, fs)
        val program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, v)
        GLES30.glAttachShader(program, f)
        GLES30.glLinkProgram(program)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, ok, 0)
        GLES30.glDeleteShader(v)
        GLES30.glDeleteShader(f)
        if (ok[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(program)
            GLES30.glDeleteProgram(program)
            throw IllegalStateException("shader link failed: $log")
        }
        return program
    }

    private fun compile(type: Int, source: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)
        val ok = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(shader)
            GLES30.glDeleteShader(shader)
            Log.e(TAG, "shader compile failed: $log")
            throw IllegalStateException("shader compile failed: $log")
        }
        return shader
    }
}
