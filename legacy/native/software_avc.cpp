/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Rescue path for OMX decoders that keep accepting AVC but cease producing output.
 * The receiver's AVC HandlerThread owns the FFmpeg context, EGL context and surface.
 */
#include <jni.h>
#include <android/native_window_jni.h>
#include <EGL/egl.h>
#include <GLES2/gl2.h>
#include <algorithm>
#include <new>
#include <unistd.h>
extern "C" {
#include <libavcodec/avcodec.h>
#include <libavutil/error.h>
}

namespace {
GLuint compileShader(GLenum type, const char *source) {
    GLuint shader = glCreateShader(type);
    glShaderSource(shader, 1, &source, nullptr);
    glCompileShader(shader);
    GLint ok = 0;
    glGetShaderiv(shader, GL_COMPILE_STATUS, &ok);
    if (ok) return shader;
    glDeleteShader(shader);
    return 0;
}

struct SoftwareAvc {
    AVCodecContext *ctx = nullptr;
    AVPacket *packet = nullptr;
    AVFrame *frame = nullptr;
    ANativeWindow *window = nullptr;
    EGLDisplay display = EGL_NO_DISPLAY;
    EGLSurface surface = EGL_NO_SURFACE;
    EGLContext context = EGL_NO_CONTEXT;
    GLuint program = 0;
    GLint sx = -1, levels = -1, matrixUV = -1;
    GLuint plane[3] = {};
    int widths[3] = {}, heights[3] = {};
    bool initialized = false;

    ~SoftwareAvc() {
        if (initialized) {
            if (context != EGL_NO_CONTEXT && eglGetCurrentContext() == context) {
                glDeleteTextures(3, plane);
                if (program) glDeleteProgram(program);
                eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
            }
            if (surface != EGL_NO_SURFACE) eglDestroySurface(display, surface);
            if (context != EGL_NO_CONTEXT) eglDestroyContext(display, context);
            eglTerminate(display);
        }
        if (window) ANativeWindow_release(window);
        av_frame_free(&frame);
        av_packet_free(&packet);
        avcodec_free_context(&ctx);
    }

    bool open(JNIEnv *env, jobject target) {
        const AVCodec *decoder = avcodec_find_decoder(AV_CODEC_ID_H264);
        if (!decoder || !target) return false;
        ctx = avcodec_alloc_context3(decoder);
        packet = av_packet_alloc();
        frame = av_frame_alloc();
        if (!ctx || !packet || !frame) return false;
        ctx->max_pixels = 2048 * 1152;
        ctx->thread_count = std::min(3L, std::max(1L, sysconf(_SC_NPROCESSORS_ONLN) - 1));
        ctx->thread_type = FF_THREAD_FRAME | FF_THREAD_SLICE;
        ctx->skip_loop_filter = AVDISCARD_NONREF;
        ctx->pkt_timebase = {1, 1000000};
        if (avcodec_open2(ctx, decoder, nullptr) < 0) return false;

        window = ANativeWindow_fromSurface(env, target);
        if (!window) return false;
        display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
        if (display == EGL_NO_DISPLAY || !eglInitialize(display, nullptr, nullptr)) return false;
        initialized = true;
        const EGLint attrs[] = {EGL_SURFACE_TYPE, EGL_WINDOW_BIT,
            EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT, EGL_RED_SIZE, 5, EGL_GREEN_SIZE, 6,
            EGL_BLUE_SIZE, 5, EGL_NONE};
        EGLConfig config;
        EGLint count = 0, format = 0;
        if (!eglChooseConfig(display, attrs, &config, 1, &count) || count != 1 ||
            !eglGetConfigAttrib(display, config, EGL_NATIVE_VISUAL_ID, &format)) return false;
        if (ANativeWindow_setBuffersGeometry(window, 0, 0, format) != 0) return false;
        const EGLint version[] = {EGL_CONTEXT_CLIENT_VERSION, 2, EGL_NONE};
        context = eglCreateContext(display, config, EGL_NO_CONTEXT, version);
        surface = eglCreateWindowSurface(display, config, window, nullptr);
        if (context == EGL_NO_CONTEXT || surface == EGL_NO_SURFACE ||
                !eglMakeCurrent(display, surface, surface, context)) return false;
        eglSwapInterval(display, 0);

        // Keep the decoded YUV planes on the native side; avoid 1080p RGB copies in the VM.
        GLuint vs = compileShader(GL_VERTEX_SHADER,
            "attribute vec2 p; varying vec2 uv; void main(){"
            "gl_Position=vec4(p,0.,1.);uv=(p*vec2(1.,-1.)+1.)*.5;}");
        GLuint fs = compileShader(GL_FRAGMENT_SHADER,
            "precision mediump float; varying vec2 uv;"
            "uniform sampler2D yTex,uTex,vTex; uniform vec3 sx; uniform vec2 levels;"
            "uniform vec4 matrixUV; void main(){"
            "float y=(texture2D(yTex,uv*vec2(sx.x,1.)).r-levels.x)*levels.y;"
            "float u=texture2D(uTex,uv*vec2(sx.y,1.)).r-0.50196;"
            "float v=texture2D(vTex,uv*vec2(sx.z,1.)).r-0.50196;"
            "gl_FragColor=vec4(y+matrixUV.x*v,y-matrixUV.y*u-matrixUV.z*v,y+matrixUV.w*u,1.);}");
        if (!vs || !fs) return false;
        program = glCreateProgram();
        glAttachShader(program, vs);
        glAttachShader(program, fs);
        glBindAttribLocation(program, 0, "p");
        glLinkProgram(program);
        glDeleteShader(vs);
        glDeleteShader(fs);
        GLint ok = 0;
        glGetProgramiv(program, GL_LINK_STATUS, &ok);
        if (!ok) return false;
        glUseProgram(program);
        glUniform1i(glGetUniformLocation(program, "yTex"), 0);
        glUniform1i(glGetUniformLocation(program, "uTex"), 1);
        glUniform1i(glGetUniformLocation(program, "vTex"), 2);
        sx = glGetUniformLocation(program, "sx");
        levels = glGetUniformLocation(program, "levels");
        matrixUV = glGetUniformLocation(program, "matrixUV");
        static const GLfloat coords[] = {-1,-1, 1,-1, -1,1, 1,1};
        glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, 0, coords);
        glEnableVertexAttribArray(0);
        glGenTextures(3, plane);
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
        return glGetError() == GL_NO_ERROR;
    }

    bool draw() {
        if (frame->format != AV_PIX_FMT_YUV420P && frame->format != AV_PIX_FMT_YUVJ420P)
            return false;
        GLfloat scale[3];
        for (int i = 0; i < 3; i++) {
            const int w = i ? (frame->width + 1) / 2 : frame->width;
            const int h = i ? (frame->height + 1) / 2 : frame->height;
            const int stride = frame->linesize[i];
            if (!frame->data[i] || w <= 0 || h <= 0 || stride < w || stride > 4096 || h > 2048)
                return false;
            scale[i] = static_cast<float>(w) / stride;
            glActiveTexture(GL_TEXTURE0 + i);
            glBindTexture(GL_TEXTURE_2D, plane[i]);
            if (widths[i] != stride || heights[i] != h) {
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
                glTexImage2D(GL_TEXTURE_2D, 0, GL_LUMINANCE, stride, h, 0, GL_LUMINANCE, GL_UNSIGNED_BYTE, nullptr);
                widths[i] = stride;
                heights[i] = h;
            }
            // A tightly packed plane needs only one upload. A cropped plane may
            // have no padding after the last visible row, so upload that row alone.
            if (stride == w) {
                glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, w, h, GL_LUMINANCE, GL_UNSIGNED_BYTE, frame->data[i]);
            } else {
                if (h > 1) glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, stride, h-1, GL_LUMINANCE,
                                            GL_UNSIGNED_BYTE, frame->data[i]);
                glTexSubImage2D(GL_TEXTURE_2D, 0, 0, h-1, w, 1, GL_LUMINANCE, GL_UNSIGNED_BYTE,
                                frame->data[i] + (h-1)*stride);
            }
        }
        glUniform3fv(sx, 1, scale);
        const bool full = frame->color_range == AVCOL_RANGE_JPEG || frame->format == AV_PIX_FMT_YUVJ420P;
        const bool hd = frame->colorspace == AVCOL_SPC_BT709 ||
            (frame->colorspace == AVCOL_SPC_UNSPECIFIED && frame->height >= 720);
        glUniform2f(levels, full ? 0.f : 16.f/255, full ? 1.f : 255.f/219);
        const float k = full ? 1.f : 255.f/224;
        glUniform4f(matrixUV, k*(hd ? 1.5748f : 1.402f),
            k*(hd ? .1873f : .3441f), k*(hd ? .4681f : .7141f), k*(hd ? 1.8556f : 1.772f));
        EGLint w = 0, h = 0;
        eglQuerySurface(display, surface, EGL_WIDTH, &w);
        eglQuerySurface(display, surface, EGL_HEIGHT, &h);
        if (w <= 0 || h <= 0) return false;
        glViewport(0, 0, w, h);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
        return glGetError() == GL_NO_ERROR && eglSwapBuffers(display, surface);
    }
};
}

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_litecast_legacy_SoftwareVideo_open(JNIEnv *env, jobject, jobject surface) {
    auto *s = new (std::nothrow) SoftwareAvc();
    if (s && s->open(env, surface)) return reinterpret_cast<intptr_t>(s);
    delete s;
    return 0;
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_litecast_legacy_SoftwareVideo_feed(JNIEnv *env, jobject, jlong ptr, jbyteArray data,
                                                 jlong ptsUs, jboolean display, jboolean behind) {
    auto *s = reinterpret_cast<SoftwareAvc *>(static_cast<intptr_t>(ptr));
    if (!s || !data) return -1;
    const int size = env->GetArrayLength(data);
    if (size <= 0 || size > 8 * 1024 * 1024) return -1;
    av_packet_unref(s->packet);
    if (av_new_packet(s->packet, size) < 0) return -1;
    env->GetByteArrayRegion(data, 0, size, reinterpret_cast<jbyte *>(s->packet->data));
    if (env->ExceptionCheck()) return -1;
    s->packet->pts = ptsUs;
    s->ctx->skip_frame = behind ? AVDISCARD_NONREF : AVDISCARD_DEFAULT;
    int status = avcodec_send_packet(s->ctx, s->packet);
    if (status < 0) return -2;
    int drawn = 0;
    while ((status = avcodec_receive_frame(s->ctx, s->frame)) == 0) {
        bool ok = !display || s->draw();
        av_frame_unref(s->frame);
        if (!ok) return -3;
        if (display) drawn++;
    }
    return status == AVERROR(EAGAIN) ? drawn : -2;
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_litecast_legacy_SoftwareVideo_close(JNIEnv *, jobject, jlong ptr) {
    delete reinterpret_cast<SoftwareAvc *>(static_cast<intptr_t>(ptr));
}
