#include <jni.h>
#include <errno.h>
#include <linux/usbdevice_fs.h>
#include <poll.h>
#include <pthread.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <unistd.h>
#include <android/log.h>

#define LOG_TAG "DirectAmpUSB"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

#define MAX_URBS 8
#define MAX_PACKETS_PER_URB 8

typedef struct {
    int fd;
    int ep_address;
    int max_packet_size;
    int packets_per_sec;
    int sample_rate;
    int channels;
    int subslot_bytes;
    int frame_bytes;
    int num_urbs;
    int packets_per_urb;

    volatile int running;
    pthread_t thread;
    pthread_mutex_t lock;
    pthread_cond_t space_cond;

    uint8_t *ring;
    size_t ring_capacity;
    size_t prefill_bytes;
    size_t ring_head;
    size_t ring_tail;
    size_t ring_used;
    int primed;
    uint8_t last_frame[16];
    int has_last_frame;

    int sample_accum;
    int last_error;
} NativeIsoStream;

static size_t ring_read(NativeIsoStream *s, uint8_t *dst, size_t max_bytes) {
    pthread_mutex_lock(&s->lock);
    if (!s->primed) {
        if (s->ring_used < s->prefill_bytes) {
            pthread_mutex_unlock(&s->lock);
            return 0;
        }
        s->primed = 1;
    }
    size_t to_read = s->ring_used < max_bytes ? s->ring_used : max_bytes;
    if (s->frame_bytes > 0) {
        to_read = (to_read / (size_t) s->frame_bytes) * (size_t) s->frame_bytes;
    }
    if (to_read > 0) {
        size_t first = s->ring_capacity - s->ring_tail;
        if (first > to_read) first = to_read;
        memcpy(dst, s->ring + s->ring_tail, first);
        if (to_read > first) {
            memcpy(dst + first, s->ring, to_read - first);
        }
        s->ring_tail = (s->ring_tail + to_read) % s->ring_capacity;
        s->ring_used -= to_read;
        if (s->frame_bytes > 0 && s->frame_bytes <= (int) sizeof(s->last_frame) &&
            to_read >= (size_t) s->frame_bytes) {
            memcpy(s->last_frame, dst + to_read - (size_t) s->frame_bytes, (size_t) s->frame_bytes);
            s->has_last_frame = 1;
        }
        pthread_cond_signal(&s->space_cond);
    }
    if (to_read < max_bytes && s->ring_used == 0) {
        /* Re-arm prefill on underrun so the ring recovers jitter cushion instead of
         * buzzing with repeated 1ms partial-packet zero gaps. */
        s->primed = 0;
    }
    pthread_mutex_unlock(&s->lock);
    return to_read;
}

static size_t ring_write_blocking(NativeIsoStream *s, const uint8_t *data, size_t out_bytes) {
    size_t fb = s->frame_bytes > 0 ? (size_t) s->frame_bytes : 4;
    size_t aligned_out = (out_bytes / fb) * fb;
    if (aligned_out == 0) return 0;

    size_t offset = 0;
    size_t min_wake = s->ring_capacity / 8;
    if (min_wake > 4096) min_wake = 4096;
    if (min_wake < 512) min_wake = 512;
    min_wake = ((min_wake + fb - 1) / fb) * fb;
    if (min_wake > s->ring_capacity / 2) {
        min_wake = (s->ring_capacity / 2 / fb) * fb;
    }
    if (min_wake < fb) min_wake = fb;

    while (offset < aligned_out && s->running) {
        pthread_mutex_lock(&s->lock);
        while (s->running && ((s->ring_capacity - s->ring_used) / fb) * fb < min_wake) {
            struct timespec ts;
            clock_gettime(CLOCK_REALTIME, &ts);
            ts.tv_nsec += 12000000L;
            if (ts.tv_nsec >= 1000000000L) {
                ts.tv_sec += 1;
                ts.tv_nsec -= 1000000000L;
            }
            pthread_cond_timedwait(&s->space_cond, &s->lock, &ts);
        }
        if (!s->running) {
            pthread_mutex_unlock(&s->lock);
            break;
        }
        size_t free_space = ((s->ring_capacity - s->ring_used) / fb) * fb;
        size_t chunk = aligned_out - offset;
        if (chunk > free_space) chunk = free_space;
        chunk = (chunk / fb) * fb;
        if (chunk > 0) {
            size_t first = s->ring_capacity - s->ring_head;
            if (first > chunk) first = chunk;
            memcpy(s->ring + s->ring_head, data + offset, first);
            if (chunk > first) {
                memcpy(s->ring, data + offset + first, chunk - first);
            }
            s->ring_head = (s->ring_head + chunk) % s->ring_capacity;
            s->ring_used += chunk;
            offset += chunk;
        }
        pthread_mutex_unlock(&s->lock);
    }
    return offset;
}

static int fill_urb_from_ring(NativeIsoStream *s, struct usbdevfs_urb *urb, uint8_t *pkt_buf) {
    int bytes_per_frame = s->channels * s->subslot_bytes;
    int total_bytes = 0;

    for (int p = 0; p < s->packets_per_urb; p++) {
        s->sample_accum += s->sample_rate;
        int frames = s->sample_accum / s->packets_per_sec;
        s->sample_accum %= s->packets_per_sec;

        int pkt_bytes = frames * bytes_per_frame;
        if (pkt_bytes > s->max_packet_size) {
            pkt_bytes = (s->max_packet_size / bytes_per_frame) * bytes_per_frame;
        }
        if (pkt_bytes < 0) pkt_bytes = 0;

        size_t read_bytes = 0;
        if (pkt_bytes > 0) {
            read_bytes = ring_read(s, pkt_buf + total_bytes, (size_t) pkt_bytes);
            if (read_bytes < (size_t) pkt_bytes) {
                memset(pkt_buf + total_bytes + read_bytes, 0, (size_t) pkt_bytes - read_bytes);
            }
        }
        urb->iso_frame_desc[p].length = (unsigned int) pkt_bytes;
        urb->iso_frame_desc[p].actual_length = 0;
        urb->iso_frame_desc[p].status = 0;
        total_bytes += pkt_bytes;
    }

    urb->buffer_length = total_bytes;
    return total_bytes;
}

static void *iso_stream_thread(void *arg) {
    NativeIsoStream *s = (NativeIsoStream *) arg;
    size_t urb_struct_size = sizeof(struct usbdevfs_urb) +
                             (size_t) s->packets_per_urb * sizeof(struct usbdevfs_iso_packet_desc);
    size_t max_urb_buf = (size_t) s->packets_per_urb * (size_t) s->max_packet_size;
    if (max_urb_buf < 64) max_urb_buf = 64;

    struct usbdevfs_urb *urbs[MAX_URBS];
    uint8_t *buffers[MAX_URBS];
    int submitted[MAX_URBS];
    memset(urbs, 0, sizeof(urbs));
    memset(buffers, 0, sizeof(buffers));
    memset(submitted, 0, sizeof(submitted));

    for (int i = 0; i < s->num_urbs; i++) {
        urbs[i] = (struct usbdevfs_urb *) calloc(1, urb_struct_size);
        buffers[i] = (uint8_t *) calloc(1, max_urb_buf);
        if (!urbs[i] || !buffers[i]) {
            s->last_error = ENOMEM;
            s->running = 0;
            goto cleanup;
        }
        urbs[i]->type = USBDEVFS_URB_TYPE_ISO;
        urbs[i]->endpoint = (unsigned char) s->ep_address;
        urbs[i]->flags = USBDEVFS_URB_ISO_ASAP;
        urbs[i]->buffer = buffers[i];
        urbs[i]->number_of_packets = s->packets_per_urb;
        urbs[i]->usercontext = (void *) (intptr_t) i;
    }

    for (int i = 0; i < s->num_urbs; i++) {
        fill_urb_from_ring(s, urbs[i], buffers[i]);
        if (ioctl(s->fd, USBDEVFS_SUBMITURB, urbs[i]) < 0) {
            s->last_error = errno;
            LOGE("Initial USBDEVFS_SUBMITURB failed: %d (%s)", errno, strerror(errno));
            s->running = 0;
            goto cleanup;
        }
        submitted[i] = 1;
    }

    while (s->running) {
        struct pollfd pfd;
        pfd.fd = s->fd;
        pfd.events = POLLOUT;
        pfd.revents = 0;

        int pr = poll(&pfd, 1, 20);
        if (pr < 0) {
            if (errno == EINTR) continue;
            s->last_error = errno;
            break;
        }

        while (s->running) {
            struct usbdevfs_urb *reaped = NULL;
            if (ioctl(s->fd, USBDEVFS_REAPURBNDELAY, &reaped) < 0) {
                if (errno == EAGAIN || errno == EINTR) break;
                s->last_error = errno;
                LOGE("USBDEVFS_REAPURBNDELAY failed: %d (%s)", errno, strerror(errno));
                s->running = 0;
                break;
            }
            if (!reaped) break;
            int idx = (int) (intptr_t) reaped->usercontext;
            if (idx >= 0 && idx < s->num_urbs) {
                submitted[idx] = 0;
                if (s->running) {
                    fill_urb_from_ring(s, reaped, buffers[idx]);
                    if (ioctl(s->fd, USBDEVFS_SUBMITURB, reaped) < 0) {
                        s->last_error = errno;
                        LOGE("Refill USBDEVFS_SUBMITURB failed: %d (%s)", errno, strerror(errno));
                        s->running = 0;
                        break;
                    }
                    submitted[idx] = 1;
                }
            }
        }
    }

cleanup:
    for (int i = 0; i < s->num_urbs; i++) {
        if (submitted[i] && urbs[i]) {
            ioctl(s->fd, USBDEVFS_DISCARDURB, urbs[i]);
        }
    }
    for (int attempt = 0; attempt < s->num_urbs * 2; attempt++) {
        struct usbdevfs_urb *reaped = NULL;
        if (ioctl(s->fd, USBDEVFS_REAPURBNDELAY, &reaped) < 0) {
            break;
        }
    }
    for (int i = 0; i < s->num_urbs; i++) {
        free(urbs[i]);
        free(buffers[i]);
    }
    return NULL;
}

JNIEXPORT jint JNICALL
Java_com_example_audio_NativeUsbAudioBridge_nativeReattachKernelDriver(
        JNIEnv *env,
        jobject thiz,
        jint fd,
        jint interface_number
) {
    (void) env;
    (void) thiz;
    if (fd < 0) return -EBADF;
    struct usbdevfs_ioctl cmd;
    memset(&cmd, 0, sizeof(cmd));
    cmd.ifno = interface_number;
    cmd.ioctl_code = USBDEVFS_CONNECT;
    cmd.data = NULL;
    int rc = ioctl(fd, USBDEVFS_IOCTL, &cmd);
    if (rc < 0) {
        int err = errno;
        LOGI("USBDEVFS_CONNECT if=%d returned %d (%s)", interface_number, -err, strerror(err));
        return -err;
    }
    LOGI("USBDEVFS_CONNECT if=%d succeeded (%d)", interface_number, rc);
    return rc;
}

JNIEXPORT jint JNICALL
Java_com_example_audio_NativeUsbAudioBridge_nativeSetInterface(
        JNIEnv *env,
        jobject thiz,
        jint fd,
        jint interface_number,
        jint alt_setting
) {
    (void) env;
    (void) thiz;
    if (fd < 0) return -EBADF;
    struct usbdevfs_setinterface setintf;
    memset(&setintf, 0, sizeof(setintf));
    setintf.interface = (unsigned int) interface_number;
    setintf.altsetting = (unsigned int) alt_setting;
    int rc = ioctl(fd, USBDEVFS_SETINTERFACE, &setintf);
    if (rc < 0) {
        int err = errno;
        LOGE("USBDEVFS_SETINTERFACE if=%d alt=%d failed: %d (%s)",
             interface_number, alt_setting, err, strerror(err));
        return -err;
    }
    return 0;
}

JNIEXPORT jint JNICALL
Java_com_example_audio_NativeUsbAudioBridge_nativeClearHalt(
        JNIEnv *env,
        jobject thiz,
        jint fd,
        jint ep_address
) {
    (void) env;
    (void) thiz;
    if (fd < 0) return -EBADF;
    unsigned int ep = (unsigned int) ep_address;
    int rc = ioctl(fd, USBDEVFS_CLEAR_HALT, &ep);
    return rc < 0 ? -errno : 0;
}

JNIEXPORT jlong JNICALL
Java_com_example_audio_NativeUsbAudioBridge_nativeStartIsoStream(
        JNIEnv *env,
        jobject thiz,
        jint fd,
        jint ep_address,
        jint max_packet_size,
        jint packets_per_sec,
        jint sample_rate,
        jint channels,
        jint subslot_bytes,
        jboolean low_latency
) {
    (void) env;
    (void) thiz;
    if (fd < 0 || max_packet_size <= 0 || packets_per_sec <= 0 || sample_rate <= 0 ||
        channels <= 0 || (subslot_bytes != 2 && subslot_bytes != 3 && subslot_bytes != 4)) {
        return 0L;
    }

    NativeIsoStream *s = (NativeIsoStream *) calloc(1, sizeof(NativeIsoStream));
    if (!s) return 0L;

    size_t frame_bytes = (size_t) channels * (size_t) subslot_bytes;
    size_t bytes_per_sec = (size_t) sample_rate * frame_bytes;
    size_t target_ring = low_latency
        ? (bytes_per_sec / 11) /* ~90 ms jitter-safe ring absorbing 20ms Android capture bursts */
        : (bytes_per_sec / 6);
    if (target_ring < 24 * 1024) target_ring = 24 * 1024;
    if (target_ring > 96 * 1024) target_ring = 96 * 1024;
    target_ring = (target_ring / frame_bytes) * frame_bytes;
    if (target_ring < frame_bytes * 64) target_ring = frame_bytes * 64;

    s->ring = (uint8_t *) calloc(1, target_ring);
    if (!s->ring) {
        free(s);
        return 0L;
    }

    size_t prefill = low_latency ? (bytes_per_sec / 33) : (target_ring / 3); /* ~30 ms prefill */
    if (prefill > target_ring / 2) prefill = target_ring / 2;
    prefill = (prefill / frame_bytes) * frame_bytes;
    if (prefill < frame_bytes * 16) prefill = frame_bytes * 16;

    s->fd = fd;
    s->ep_address = ep_address;
    s->max_packet_size = max_packet_size;
    s->packets_per_sec = packets_per_sec;
    s->sample_rate = sample_rate;
    s->channels = channels;
    s->subslot_bytes = subslot_bytes;
    s->frame_bytes = (int) frame_bytes;
    s->num_urbs = low_latency ? 4 : 6;
    s->packets_per_urb = low_latency ? 5 : 6;
    s->ring_capacity = target_ring;
    s->prefill_bytes = prefill;
    s->primed = 0;
    s->has_last_frame = 0;
    s->running = 1;

    pthread_mutex_init(&s->lock, NULL);
    pthread_cond_init(&s->space_cond, NULL);

    if (pthread_create(&s->thread, NULL, iso_stream_thread, s) != 0) {
        pthread_cond_destroy(&s->space_cond);
        pthread_mutex_destroy(&s->lock);
        free(s->ring);
        free(s);
        return 0L;
    }

    return (jlong) (intptr_t) s;
}

JNIEXPORT jint JNICALL
Java_com_example_audio_NativeUsbAudioBridge_nativeWriteIsoPcm16(
        JNIEnv *env,
        jobject thiz,
        jlong stream_ptr,
        jbyteArray pcm16_array,
        jint byte_length
) {
    (void) thiz;
    if (stream_ptr == 0L || !pcm16_array || byte_length <= 0) return -EINVAL;
    NativeIsoStream *s = (NativeIsoStream *) (intptr_t) stream_ptr;
    if (!s->running) return s->last_error ? -s->last_error : -EPIPE;

    jbyte *src = (*env)->GetByteArrayElements(env, pcm16_array, NULL);
    if (!src) return -ENOMEM;

    int sample_count = byte_length / 2;
    size_t out_bytes = (size_t) sample_count * (size_t) s->subslot_bytes;
    uint8_t *converted = (uint8_t *) malloc(out_bytes);
    if (!converted) {
        (*env)->ReleaseByteArrayElements(env, pcm16_array, src, JNI_ABORT);
        return -ENOMEM;
    }

    const uint8_t *in_u8 = (const uint8_t *) src;
    if (s->subslot_bytes == 2) {
        memcpy(converted, in_u8, out_bytes);
    } else if (s->subslot_bytes == 3) {
        for (int i = 0; i < sample_count; i++) {
            converted[i * 3] = 0x00;
            converted[i * 3 + 1] = in_u8[i * 2];
            converted[i * 3 + 2] = in_u8[i * 2 + 1];
        }
    } else {
        for (int i = 0; i < sample_count; i++) {
            converted[i * 4] = 0x00;
            converted[i * 4 + 1] = 0x00;
            converted[i * 4 + 2] = in_u8[i * 2];
            converted[i * 4 + 3] = in_u8[i * 2 + 1];
        }
    }

    (*env)->ReleaseByteArrayElements(env, pcm16_array, src, JNI_ABORT);

    size_t written = ring_write_blocking(s, converted, out_bytes);
    free(converted);
    return (jint) written;
}

JNIEXPORT jint JNICALL
Java_com_example_audio_NativeUsbAudioBridge_nativeWriteIsoPcm24(
        JNIEnv *env,
        jobject thiz,
        jlong stream_ptr,
        jbyteArray pcm24_array,
        jint byte_length
) {
    (void) thiz;
    if (stream_ptr == 0L || !pcm24_array || byte_length <= 2) return -EINVAL;
    NativeIsoStream *s = (NativeIsoStream *) (intptr_t) stream_ptr;
    if (!s->running) return s->last_error ? -s->last_error : -EPIPE;

    jbyte *src = (*env)->GetByteArrayElements(env, pcm24_array, NULL);
    if (!src) return -ENOMEM;

    int sample_count = byte_length / 3;
    const uint8_t *in_u8 = (const uint8_t *) src;
    size_t written = 0;

    if (s->subslot_bytes == 3) {
        size_t out_bytes = (size_t) sample_count * 3;
        written = ring_write_blocking(s, in_u8, out_bytes);
        (*env)->ReleaseByteArrayElements(env, pcm24_array, src, JNI_ABORT);
        return (jint) written;
    }

    size_t out_bytes = (size_t) sample_count * (size_t) s->subslot_bytes;
    uint8_t *converted = (uint8_t *) malloc(out_bytes);
    if (!converted) {
        (*env)->ReleaseByteArrayElements(env, pcm24_array, src, JNI_ABORT);
        return -ENOMEM;
    }

    if (s->subslot_bytes == 4) {
        for (int i = 0; i < sample_count; i++) {
            converted[i * 4] = 0x00;
            converted[i * 4 + 1] = in_u8[i * 3];
            converted[i * 4 + 2] = in_u8[i * 3 + 1];
            converted[i * 4 + 3] = in_u8[i * 3 + 2];
        }
    } else {
        for (int i = 0; i < sample_count; i++) {
            converted[i * 2] = in_u8[i * 3 + 1];
            converted[i * 2 + 1] = in_u8[i * 3 + 2];
        }
    }

    (*env)->ReleaseByteArrayElements(env, pcm24_array, src, JNI_ABORT);
    written = ring_write_blocking(s, converted, out_bytes);
    free(converted);
    return (jint) written;
}

JNIEXPORT void JNICALL
Java_com_example_audio_NativeUsbAudioBridge_nativeDrainIsoStream(
        JNIEnv *env,
        jobject thiz,
        jlong stream_ptr
) {
    (void) env;
    (void) thiz;
    if (stream_ptr == 0L) return;
    NativeIsoStream *s = (NativeIsoStream *) (intptr_t) stream_ptr;

    for (int wait_step = 0; wait_step < 40; wait_step++) {
        pthread_mutex_lock(&s->lock);
        size_t used = s->ring_used;
        int running = s->running;
        pthread_mutex_unlock(&s->lock);
        if (!running || used == 0) break;
        usleep(15000);
    }
}

JNIEXPORT void JNICALL
Java_com_example_audio_NativeUsbAudioBridge_nativeStopIsoStream(
        JNIEnv *env,
        jobject thiz,
        jlong stream_ptr
) {
    (void) env;
    (void) thiz;
    if (stream_ptr == 0L) return;
    NativeIsoStream *s = (NativeIsoStream *) (intptr_t) stream_ptr;

    pthread_mutex_lock(&s->lock);
    s->running = 0;
    pthread_cond_broadcast(&s->space_cond);
    pthread_mutex_unlock(&s->lock);

    pthread_join(s->thread, NULL);
    pthread_cond_destroy(&s->space_cond);
    pthread_mutex_destroy(&s->lock);
    free(s->ring);
    free(s);
}
