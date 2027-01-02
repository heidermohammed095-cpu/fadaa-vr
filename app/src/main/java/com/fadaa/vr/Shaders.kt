package com.fadaa.vr

object Shaders {

    /** سطح: موقع + إحداثي نسيج، مع مصفوفة نسيج اختيارية. */
    const val MESH_VS = """#version 300 es
uniform mat4 uMvp;
uniform mat4 uTexMat;
in vec3 aPos;
in vec2 aUv;
out vec2 vUv;
out vec2 vSt;
void main() {
    vUv = aUv;
    vSt = (uTexMat * vec4(aUv, 0.0, 1.0)).xy;
    gl_Position = uMvp * vec4(aPos, 1.0);
}"""

    private const val ROUNDED = """
float rrect(vec2 uv, vec2 size, float r) {
    vec2 p = (uv - 0.5) * size;
    vec2 q = abs(p) - (size * 0.5 - vec2(r));
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
}
float edgeAlpha(float d) {
    float aa = max(fwidth(d), 1e-5);
    return 1.0 - smoothstep(-aa, aa, d);
}"""

    /** صفحة الويب: نسيج خارجي، زوايا مدوّرة، إضاءة. */
    const val WEB_FS = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;
uniform samplerExternalOES uTex;
uniform vec2 uSize;
uniform float uRadius;
uniform float uAlpha;
uniform float uBright;
in vec2 vUv;
in vec2 vSt;
out vec4 o;
$ROUNDED
void main() {
    float a = edgeAlpha(rrect(vUv, uSize, uRadius)) * uAlpha;
    vec3 c = texture(uTex, vSt).rgb * uBright;
    o = vec4(c * a, a);
}"""

    /** واجهة مرسومة (ألوان مضروبة بالشفافية مسبقاً). */
    const val VIEW_FS = """#version 300 es
precision mediump float;
uniform sampler2D uTex;
uniform float uAlpha;
in vec2 vUv;
out vec4 o;
void main() {
    o = texture(uTex, vec2(vUv.x, 1.0 - vUv.y)) * uAlpha;
}"""

    /**
     * أشكال: 0 مستطيل مدوّر، 1 حلقة، 2 قرص، 3 قوس زاوية، 4 توهج أرضي.
     */
    const val SHAPE_FS = """#version 300 es
precision mediump float;
uniform int uShape;
uniform vec4 uColor;
uniform vec2 uSize;
uniform float uRadius;
uniform vec2 uQuad;
uniform float uProgress;
in vec2 vUv;
out vec4 o;
$ROUNDED
void main() {
    float a = 0.0;
    if (uShape == 0) {
        a = edgeAlpha(rrect(vUv, uSize, uRadius));
    } else if (uShape == 1) {
        float d = abs(length(vUv - 0.5) - 0.36) - 0.07;
        a = edgeAlpha(d);
        if (uProgress > 0.0) {
            vec2 p = vUv - 0.5;
            float ang = atan(p.x, p.y) / 6.2831853 + 0.5;
            float ring = edgeAlpha(abs(length(p) - 0.46) - 0.04);
            a = max(a, ring * step(ang, uProgress));
        }
    } else if (uShape == 2) {
        a = edgeAlpha(length(vUv - 0.5) - 0.45);
    } else if (uShape == 3) {
        vec2 p = vUv - 0.5;
        float d = abs(length(p) - 0.33) - 0.055;
        a = edgeAlpha(d);
        // نخلي ربع الدائرة اللي برّه زاوية النافذة بس
        a *= step(0.0, p.x * uQuad.x) * step(0.0, p.y * uQuad.y);
    } else {
        float r = length(vUv - 0.5) * 2.0;
        a = exp(-r * r * 3.5);
    }
    o = vec4(uColor.rgb * uColor.a * a, uColor.a * a);
}"""

    /**
     * الكاميرا: الصورة جاية مستقيمة للوضع العمودي، والتطبيق أفقي،
     * فندوّرها ربع دورة هنا قبل مصفوفة الكاميرا.
     */
    const val PASS_FS = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;
uniform samplerExternalOES uTex;
uniform mat4 uCamMat;
uniform int uRot;
uniform int uCorners;
uniform vec2 uC[4];
uniform float uDim;
uniform float uVignette;
uniform int uMask;
uniform vec2 uLm[21];
uniform float uAspect;
uniform float uRadius;
in vec2 vUv;
out vec4 o;
// عظام اليد: أزواج مفاصل. الكف أعرض من الأصابع.
const int B0[23] = int[23](0,1,2,3, 0,5,6,7, 0,9,10,11, 0,13,14,15, 0,17,18,19, 5,9,13);
const int B1[23] = int[23](1,2,3,4, 5,6,7,8, 9,10,11,12, 13,14,15,16, 17,18,19,20, 9,13,17);
float segDist(vec2 p, vec2 a, vec2 b) {
    vec2 pa = p - a; vec2 ba = b - a;
    float h = clamp(dot(pa, ba) / max(dot(ba, ba), 1e-6), 0.0, 1.0);
    return length(pa - ba * h);
}
void main() {
    vec2 u = vUv;
    vec2 tc;
    if (uCorners == 1) {
        // ARCore: زوايا الشاشة جاهزة بإحداثيات النسيج
        tc = mix(mix(uC[0], uC[1], u.x), mix(uC[2], uC[3], u.x), u.y);
    } else {
        vec2 st;
        if (uRot == 1) st = vec2(u.y, 1.0 - u.x);
        else if (uRot == 2) st = vec2(1.0 - u.x, 1.0 - u.y);
        else if (uRot == 3) st = vec2(1.0 - u.y, u.x);
        else st = u;
        tc = (uCamMat * vec4(st, 0.0, 1.0)).xy;
    }
    vec3 c = texture(uTex, tc).rgb * uDim;
    if (uMask == 1) {
        // نرسم يدك الحقيقية فوق النوافذ: بس البكسلات القريبة من عظام اليد
        vec2 p = vec2(u.x * uAspect, u.y);
        float d = 10.0;
        for (int i = 0; i < 23; i++) {
            vec2 a = vec2(uLm[B0[i]].x * uAspect, uLm[B0[i]].y);
            vec2 b = vec2(uLm[B1[i]].x * uAspect, uLm[B1[i]].y);
            float r = (B0[i] == 0 || i >= 20) ? uRadius * 1.7 : uRadius;
            d = min(d, segDist(p, a, b) - r);
        }
        float a = 1.0 - smoothstep(-uRadius * 0.35, uRadius * 0.15, d);
        o = vec4(c * a, a);
        return;
    }
    float v = uVignette;
    float e = smoothstep(0.0, v, u.x) * smoothstep(0.0, v, 1.0 - u.x)
            * smoothstep(0.0, v, u.y) * smoothstep(0.0, v, 1.0 - u.y);
    o = vec4(c * e, 1.0);
}"""

    const val SKY_VS = """#version 300 es
uniform mat4 uInvVP;
in vec2 aPos;
out vec3 vDir;
void main() {
    vec4 p = uInvVP * vec4(aPos, 1.0, 1.0);
    vDir = p.xyz / p.w;
    gl_Position = vec4(aPos, 0.999, 1.0);
}"""

    const val SKY_FS = """#version 300 es
precision highp float;
uniform sampler2D uPano;
uniform int uHasPano;
uniform int uEnv;
uniform float uTime;
uniform float uBright;
in vec3 vDir;
out vec4 o;
const float PI = 3.14159265;
float hash(vec3 p) { p = fract(p * 0.3183099 + 0.1); p *= 17.0; return fract(p.x * p.y * p.z * (p.x + p.y + p.z)); }
float noise(vec3 x) {
    vec3 i = floor(x); vec3 f = fract(x); f = f * f * (3.0 - 2.0 * f);
    return mix(mix(mix(hash(i), hash(i + vec3(1,0,0)), f.x), mix(hash(i + vec3(0,1,0)), hash(i + vec3(1,1,0)), f.x), f.y),
               mix(mix(hash(i + vec3(0,0,1)), hash(i + vec3(1,0,1)), f.x), mix(hash(i + vec3(0,1,1)), hash(i + vec3(1,1,1)), f.x), f.y), f.z);
}
float fbm(vec3 p) { float a = 0.5; float s = 0.0; for (int i = 0; i < 5; i++) { s += a * noise(p); p *= 2.03; a *= 0.5; } return s; }
vec3 stars(vec3 d) {
    vec3 p = d * 260.0; vec3 i = floor(p); float h = hash(i);
    if (h < 0.995) return vec3(0.0);
    float tw = 0.55 + 0.45 * sin(uTime * 1.7 + h * 90.0);
    return vec3(0.9, 0.95, 1.0) * tw * smoothstep(0.45, 0.0, length(fract(p) - 0.5));
}
vec3 procedural(vec3 d) {
    float y = d.y;
    if (uEnv == 1) {
        vec3 fireDir = normalize(vec3(0.9, -1.15, -2.0));
        float glow = exp(-pow(length(d - fireDir), 2.0) * 6.0);
        if (y > 0.0) {
            vec3 sky = mix(vec3(0.03, 0.04, 0.10), vec3(0.0, 0.0, 0.025), pow(y, 0.6));
            sky += vec3(0.08, 0.06, 0.10) * fbm(d * 4.0 + vec3(0.0, 0.0, uTime * 0.01)) * (1.0 - y);
            return sky + stars(d) + vec3(0.18, 0.06, 0.01) * glow * 0.5;
        }
        vec3 g = vec3(0.035, 0.028, 0.02) * (0.5 + fbm(d * 30.0));
        return g + vec3(0.55, 0.2, 0.04) * glow;
    } else if (uEnv == 2) {
        vec3 sunDir = normalize(vec3(-0.6, 0.06, -0.8));
        float sun = exp(-length(d - sunDir) * 28.0) + 0.25 * exp(-length(d - sunDir) * 4.0);
        float h = 0.035 * fbm(vec3(atan(d.x, d.z) * 3.0, 0.0, 0.0)) - 0.01;
        if (y > h) {
            vec3 sky = mix(vec3(0.98, 0.58, 0.32), vec3(0.22, 0.17, 0.42), pow(clamp(y, 0.0, 1.0), 0.45));
            return sky + vec3(1.0, 0.75, 0.45) * sun;
        }
        float dune = fbm(vec3(d.x / max(-y, 0.02), 0.0, d.z / max(-y, 0.02)) * 0.6);
        vec3 sand = mix(vec3(0.45, 0.26, 0.15), vec3(0.88, 0.58, 0.34), dune);
        return sand * (0.55 + 0.45 * clamp(1.0 + y * 3.0, 0.0, 1.0));
    } else if (uEnv == 3) {
        if (y > 0.0) {
            vec3 sky = mix(vec3(0.80, 0.84, 0.88), vec3(0.62, 0.68, 0.76), y);
            return sky * (0.9 + 0.1 * fbm(d * 3.0));
        }
        float trees = step(0.72, fbm(vec3(atan(d.x, d.z) * 14.0, 0.0, 0.0))) * smoothstep(-0.02, 0.0, y + 0.03);
        vec3 snow = vec3(0.93, 0.95, 0.98) * (0.85 + 0.15 * fbm(d * 40.0));
        return mix(snow, vec3(0.25, 0.30, 0.32), trees * 0.7);
    } else if (uEnv == 4 || uEnv == 5) {
        float fog = uEnv == 5 ? 1.0 : 0.35;
        float ang = atan(d.x, d.z);
        float trunks = smoothstep(0.55, 0.62, noise(vec3(ang * 40.0, 0.0, 0.0)));
        vec3 sky = mix(vec3(0.70, 0.82, 0.86), vec3(0.42, 0.62, 0.78), clamp(y, 0.0, 1.0));
        vec3 canopy = vec3(0.12, 0.24, 0.10) * (0.6 + 0.6 * fbm(d * 18.0));
        float canopyMask = smoothstep(0.25, 0.5, y + 0.2 * fbm(d * 6.0));
        vec3 c = mix(sky, canopy, canopyMask * 0.85);
        vec3 ground = vec3(0.16, 0.22, 0.10) * (0.6 + 0.6 * fbm(d * 50.0));
        if (y < 0.0) c = ground;
        c = mix(c, vec3(0.10, 0.08, 0.06), trunks * (1.0 - canopyMask) * step(-0.3, y));
        vec3 fogc = uEnv == 5 ? vec3(0.70, 0.73, 0.72) : vec3(0.75, 0.82, 0.82);
        return mix(c, fogc, fog * (1.0 - abs(y)) * 0.75);
    }
    return vec3(0.0);
}
void main() {
    vec3 d = normalize(vDir);
    vec3 c;
    if (uHasPano == 1) {
        float u = atan(d.x, -d.z) / (2.0 * PI) + 0.5;
        float v = acos(clamp(d.y, -1.0, 1.0)) / PI;
        c = texture(uPano, vec2(u, v)).rgb;
        if (uEnv == 1) c += stars(d) * step(0.05, d.y) * 0.5;
    } else {
        c = procedural(d);
    }
    o = vec4(c * uBright, 1.0);
}"""

    const val PART_VS = """#version 300 es
uniform mat4 uVP;
uniform float uScale;
in vec3 aPos;
in vec4 aCol;
in float aSize;
out vec4 vCol;
void main() {
    vec4 p = uVP * vec4(aPos, 1.0);
    gl_Position = p;
    gl_PointSize = clamp(aSize * uScale / max(p.w, 0.05), 1.0, 256.0);
    vCol = aCol;
}"""

    const val PART_FS = """#version 300 es
precision mediump float;
in vec4 vCol;
out vec4 o;
void main() {
    float r = length(gl_PointCoord - 0.5) * 2.0;
    float a = vCol.a * smoothstep(1.0, 0.0, r);
    o = vec4(vCol.rgb * a, a);
}"""

    const val DISTORT_VS = """#version 300 es
in vec2 aPos;
in vec2 aUvR;
in vec2 aUvG;
in vec2 aUvB;
out vec2 vR;
out vec2 vG;
out vec2 vB;
void main() {
    vR = aUvR; vG = aUvG; vB = aUvB;
    gl_Position = vec4(aPos, 0.0, 1.0);
}"""

    const val DISTORT_FS = """#version 300 es
precision mediump float;
uniform sampler2D uTex;
in vec2 vR;
in vec2 vG;
in vec2 vB;
out vec4 o;
float inside(vec2 u) {
    vec2 e = smoothstep(vec2(0.0), vec2(0.01), u) * smoothstep(vec2(0.0), vec2(0.01), 1.0 - u);
    return e.x * e.y;
}
void main() {
    float r = texture(uTex, vR).r * inside(vR);
    float g = texture(uTex, vG).g * inside(vG);
    float b = texture(uTex, vB).b * inside(vB);
    o = vec4(r, g, b, 1.0);
}"""
}
