package app.spotmeasure.android;

import static android.opengl.GLES20.*;
import android.opengl.GLES11Ext;
import com.google.ar.core.Coordinates2d;
import com.google.ar.core.Frame;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

final class CameraBackground {
    private final FloatBuffer vertices = buffer(-1, -1, 1, -1, -1, 1, 1, 1);
    private final FloatBuffer uv = buffer(0, 0, 0, 0, 0, 0, 0, 0);
    private int program;
    private int position;
    private int texCoord;
    private int texture;
    private boolean mapped;

    int create() {
        int[] names = new int[1];
        glGenTextures(1, names, 0);
        texture = names[0];
        int target = GLES11Ext.GL_TEXTURE_EXTERNAL_OES;
        glBindTexture(target, texture);
        glTexParameteri(target, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(target, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(target, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(target, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        program = glCreateProgram();
        glAttachShader(program, shader(GL_VERTEX_SHADER,
            "attribute vec2 p; attribute vec2 t; varying vec2 uv;"
            + "void main(){gl_Position=vec4(p,0.0,1.0); uv=t;}"));
        glAttachShader(program, shader(GL_FRAGMENT_SHADER,
            "#extension GL_OES_EGL_image_external : require\n"
            + "precision mediump float; varying vec2 uv; uniform samplerExternalOES camera;"
            + "void main(){gl_FragColor=texture2D(camera,uv);}"));
        glLinkProgram(program);
        int[] linked = new int[1];
        glGetProgramiv(program, GL_LINK_STATUS, linked, 0);
        if (linked[0] == 0) throw new IllegalStateException(glGetProgramInfoLog(program));
        position = glGetAttribLocation(program, "p");
        texCoord = glGetAttribLocation(program, "t");
        mapped = false;
        return texture;
    }

    void draw(Frame frame) {
        if (frame.getTimestamp() == 0) return;
        if (!mapped || frame.hasDisplayGeometryChanged()) {
            ((java.nio.Buffer) vertices).rewind();
            ((java.nio.Buffer) uv).rewind();
            frame.transformCoordinates2d(Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES,
                vertices, Coordinates2d.TEXTURE_NORMALIZED, uv);
            mapped = true;
        }
        ((java.nio.Buffer) vertices).rewind();
        ((java.nio.Buffer) uv).rewind();
        glUseProgram(program);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture);
        glVertexAttribPointer(position, 2, GL_FLOAT, false, 0, vertices);
        glVertexAttribPointer(texCoord, 2, GL_FLOAT, false, 0, uv);
        glEnableVertexAttribArray(position);
        glEnableVertexAttribArray(texCoord);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
        glDisableVertexAttribArray(position);
        glDisableVertexAttribArray(texCoord);
    }

    private static int shader(int type, String source) {
        int shader = glCreateShader(type);
        glShaderSource(shader, source);
        glCompileShader(shader);
        int[] compiled = new int[1];
        glGetShaderiv(shader, GL_COMPILE_STATUS, compiled, 0);
        if (compiled[0] == 0) throw new IllegalStateException(glGetShaderInfoLog(shader));
        return shader;
    }

    private static FloatBuffer buffer(float... values) {
        FloatBuffer result = ByteBuffer.allocateDirect(values.length * Float.BYTES)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();
        ((java.nio.Buffer) result.put(values)).rewind();
        return result;
    }
}
