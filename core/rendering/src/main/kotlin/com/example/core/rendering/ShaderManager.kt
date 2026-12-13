package com.example.core.rendering

import android.opengl.GLES30

/**
 * Compiles and links GLSL ES 3.00 shader programs with explicit status validation.
 */
class ShaderManager {

    var programId: Int = 0
        private set

    fun createProgram(vertexSource: String, fragmentSource: String): Int {
        deleteProgram()

        val vertexShader = compileShader(GLES30.GL_VERTEX_SHADER, vertexSource)
        val fragmentShader = try {
            compileShader(GLES30.GL_FRAGMENT_SHADER, fragmentSource)
        } catch (t: Throwable) {
            GLES30.glDeleteShader(vertexShader)
            throw t
        }

        val program = GLES30.glCreateProgram()
        if (program == 0) {
            GLES30.glDeleteShader(vertexShader)
            GLES30.glDeleteShader(fragmentShader)
            throw IllegalStateException("Failed to create OpenGL ES 3.0 program object.")
        }

        GLES30.glAttachShader(program, vertexShader)
        GLES30.glAttachShader(program, fragmentShader)
        GLES30.glLinkProgram(program)

        val linkStatus = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, linkStatus, 0)
        if (linkStatus[0] == 0) {
            val infoLog = GLES30.glGetProgramInfoLog(program)
            GLES30.glDeleteProgram(program)
            GLES30.glDeleteShader(vertexShader)
            GLES30.glDeleteShader(fragmentShader)
            throw IllegalStateException("Program link failed: $infoLog")
        }

        GLES30.glDetachShader(program, vertexShader)
        GLES30.glDetachShader(program, fragmentShader)
        GLES30.glDeleteShader(vertexShader)
        GLES30.glDeleteShader(fragmentShader)

        programId = program
        return program
    }

    fun use() {
        if (programId != 0) {
            GLES30.glUseProgram(programId)
        }
    }

    fun getUniformLocation(name: String): Int {
        if (programId == 0) return -1
        return GLES30.glGetUniformLocation(programId, name)
    }

    fun deleteProgram() {
        if (programId != 0) {
            GLES30.glDeleteProgram(programId)
            programId = 0
        }
    }

    fun resetHandleOnContextLost() {
        programId = 0
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES30.glCreateShader(type)
        if (shader == 0) {
            throw IllegalStateException("Failed to create shader of type $type")
        }

        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)

        val compileStatus = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, compileStatus, 0)
        if (compileStatus[0] == 0) {
            val infoLog = GLES30.glGetShaderInfoLog(shader)
            GLES30.glDeleteShader(shader)
            val label = if (type == GLES30.GL_VERTEX_SHADER) "VERTEX" else "FRAGMENT"
            throw IllegalStateException("$label shader compilation failed: $infoLog")
        }

        return shader
    }
}
