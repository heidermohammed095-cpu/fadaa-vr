package com.fadaa.vr

object Shaders {

    /** لوح النافذة: نسيج خارجي جاي من SurfaceTexture. */
    val PANEL_VS = """#version 300 es
        uniform mat4 uMvp;
        in vec3 aPos;
        in vec2 aUv;
        out vec2 vUv;
        void main() {
            vUv = aUv;
            gl_Position = uMvp * vec4(aPos, 1.0);
        }
    """.trimIndent()

    val PANEL_FS = """#version 300 es
        #extension GL_OES_EGL_image_external_essl3 : require
        precision mediump float;
        uniform samplerExternalOES uTex;
        uniform float uBrightness;
        uniform float uContrast;
        in vec2 vUv;
        out vec4 fragColor;
        void main() {
            vec4 c = texture(uTex, vUv);
            // طبقة القراءة: رفع التباين حول المنتصف ثم السطوع.
            vec3 rgb = (c.rgb - 0.5) * uContrast + 0.5;
            fragColor = vec4(clamp(rgb * uBrightness, 0.0, 1.0), c.a);
        }
    """.trimIndent()

    /** أشكال بسيطة بلون واحد: المؤشر، الإطارات، الشبكة. */
    val SOLID_VS = """#version 300 es
        uniform mat4 uMvp;
        in vec3 aPos;
        void main() {
            gl_Position = uMvp * vec4(aPos, 1.0);
        }
    """.trimIndent()

    val SOLID_FS = """#version 300 es
        precision mediump float;
        uniform vec4 uColor;
        out vec4 fragColor;
        void main() { fragColor = uColor; }
    """.trimIndent()

    /**
     * تمريرة تصحيح العدسات.
     * الشبكة محسوبة على المعالج: كل رأس عنده موقعه على الشاشة
     * وثلاث إحداثيات نسيج — واحدة لكل قناة لونية. هذا اللي يشيل
     * الهالة الملونة عن حواف الحروف.
     */
    val DISTORT_VS = """#version 300 es
        in vec2 aPos;
        in vec2 aUvR;
        in vec2 aUvG;
        in vec2 aUvB;
        out vec2 vUvR;
        out vec2 vUvG;
        out vec2 vUvB;
        void main() {
            vUvR = aUvR;
            vUvG = aUvG;
            vUvB = aUvB;
            gl_Position = vec4(aPos, 0.0, 1.0);
        }
    """.trimIndent()

    val DISTORT_FS = """#version 300 es
        precision mediump float;
        uniform sampler2D uTex;
        in vec2 vUvR;
        in vec2 vUvG;
        in vec2 vUvB;
        out vec4 fragColor;

        float inside(vec2 uv) {
            vec2 s = step(vec2(0.0), uv) * step(uv, vec2(1.0));
            return s.x * s.y;
        }

        void main() {
            float r = texture(uTex, vUvR).r * inside(vUvR);
            float g = texture(uTex, vUvG).g * inside(vUvG);
            float b = texture(uTex, vUvB).b * inside(vUvB);
            fragColor = vec4(r, g, b, 1.0);
        }
    """.trimIndent()

    /** خلفية الواقع المختلط: صورة الكاميرا تملأ المشهد خلف النوافذ. */
    val PASSTHROUGH_VS = """#version 300 es
        uniform mat4 uTexMatrix;
        uniform vec2 uScale;
        in vec2 aPos;
        in vec2 aUv;
        out vec2 vUv;
        void main() {
            vec2 c = (aUv - 0.5) * uScale + 0.5;
            vUv = (uTexMatrix * vec4(c, 0.0, 1.0)).xy;
            gl_Position = vec4(aPos, 0.0, 1.0);
        }
    """.trimIndent()

    val PASSTHROUGH_FS = """#version 300 es
        #extension GL_OES_EGL_image_external_essl3 : require
        precision mediump float;
        uniform samplerExternalOES uTex;
        uniform float uDim;
        in vec2 vUv;
        out vec4 fragColor;
        void main() {
            vec3 c = texture(uTex, vUv).rgb * uDim;
            fragColor = vec4(c, 1.0);
        }
    """.trimIndent()
}
