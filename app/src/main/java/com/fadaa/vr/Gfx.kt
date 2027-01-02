package com.fadaa.vr

import android.opengl.GLES30

/** برنامج شيدر مع ذاكرة لمواقع المتغيرات. */
class Prog(vs: String, fs: String) {
    val id = GlUtil.program(vs, fs)
    private val u = HashMap<String, Int>()
    private val a = HashMap<String, Int>()
    fun u(name: String): Int = u.getOrPut(name) { GLES30.glGetUniformLocation(id, name) }
    fun a(name: String): Int = a.getOrPut(name) { GLES30.glGetAttribLocation(id, name) }
    fun use() = GLES30.glUseProgram(id)
}
