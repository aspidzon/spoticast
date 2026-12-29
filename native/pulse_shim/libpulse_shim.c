#define _GNU_SOURCE
#include <arpa/inet.h>
#include <errno.h>
#include <fcntl.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <pthread.h>
#include <pulse/pulseaudio.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <time.h>
#include <unistd.h>

/*
 * Spoticast lightweight libpulse.so.0 shim for Spotify Soloist on Android.
 *
 * Exports the exact 48 pa_* symbols loaded via dlopen("libpulse.so.0") by
 * Soloist, runs an internal recursive pthread mainloop for async callbacks,
 * and streams PCM frames + control events over loopback TCP to Kotlin's
 * AudioBridgeServer (127.0.0.1:$SPOTICAST_AUDIO_PORT).
 *
 * Binary framing (big-endian):
 *   [1 byte opcode][4 byte payload_len][payload]
 *   0x01 OPEN   : [4B sample_rate][1B channels][1B pa_sample_format]
 *   0x02 WRITE  : raw PCM bytes
 *   0x03 CORK   : [1B 0|1]
 *   0x04 FLUSH  : empty
 *   0x05 VOLUME : [4B uint32 pa_volume_t]
 *   0x06 CLOSE  : empty
 */

#define OP_OPEN   0x01
#define OP_WRITE  0x02
#define OP_CORK   0x03
#define OP_FLUSH  0x04
#define OP_VOLUME 0x05
#define OP_CLOSE  0x06

#define VIRTUAL_SINK_INDEX       1u
#define VIRTUAL_SINK_INPUT_INDEX 1u
#define DEFAULT_TARGET_BUF_US    450000ULL /* 450ms target writable window (< 600ms AudioTrack buf) */

/* ---------- Helpers ---------- */

static uint64_t now_mono_us(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000000ULL + (uint64_t)(ts.tv_nsec / 1000L);
}

static void init_channel_map(pa_channel_map *map, uint8_t channels) {
    if (!map) return;
    memset(map, 0, sizeof(*map));
    if (channels > PA_CHANNELS_MAX) channels = PA_CHANNELS_MAX;
    map->channels = channels;
    if (channels == 1) {
        map->map[0] = PA_CHANNEL_POSITION_MONO;
    } else if (channels >= 2) {
        map->map[0] = PA_CHANNEL_POSITION_FRONT_LEFT;
        map->map[1] = PA_CHANNEL_POSITION_FRONT_RIGHT;
        for (uint8_t i = 2; i < channels; i++) {
            map->map[i] = PA_CHANNEL_POSITION_AUX0 + (pa_channel_position_t)(i - 2);
        }
    }
}

static size_t sample_size_for_format(pa_sample_format_t fmt) {
    switch (fmt) {
        case PA_SAMPLE_U8:
        case PA_SAMPLE_ALAW:
        case PA_SAMPLE_ULAW:
            return 1;
        case PA_SAMPLE_S16LE:
        case PA_SAMPLE_S16BE:
            return 2;
        case PA_SAMPLE_S24LE:
        case PA_SAMPLE_S24BE:
            return 3;
        case PA_SAMPLE_FLOAT32LE:
        case PA_SAMPLE_FLOAT32BE:
        case PA_SAMPLE_S32LE:
        case PA_SAMPLE_S32BE:
        case PA_SAMPLE_S24_32LE:
        case PA_SAMPLE_S24_32BE:
            return 4;
        default:
            return 4;
    }
}

static size_t frame_size_for_spec(const pa_sample_spec *ss) {
    if (!ss || ss->channels == 0) return 8;
    return sample_size_for_format(ss->format) * (size_t)ss->channels;
}

static uint64_t bytes_per_sec_for_spec(const pa_sample_spec *ss) {
    if (!ss || ss->rate == 0 || ss->channels == 0) return 44100ULL * 2ULL * 4ULL;
    return (uint64_t)ss->rate * (uint64_t)frame_size_for_spec(ss);
}

static int get_audio_port(void) {
    const char *env = getenv("SPOTICAST_AUDIO_PORT");
    if (!env || !*env) return -1;
    int port = atoi(env);
    if (port <= 0 || port > 65535) return -1;
    return port;
}

static void write_be32(uint8_t *dst, uint32_t v) {
    dst[0] = (uint8_t)((v >> 24) & 0xFFu);
    dst[1] = (uint8_t)((v >> 16) & 0xFFu);
    dst[2] = (uint8_t)((v >> 8) & 0xFFu);
    dst[3] = (uint8_t)(v & 0xFFu);
}

static int send_all(int fd, const void *buf, size_t len) {
    const uint8_t *p = (const uint8_t *)buf;
    size_t sent = 0;
    while (sent < len) {
        ssize_t n = send(fd, p + sent, len - sent, MSG_NOSIGNAL);
        if (n < 0) {
            if (errno == EINTR) continue;
            return -1;
        }
        if (n == 0) return -1;
        sent += (size_t)n;
    }
    return 0;
}

static int send_frame(int fd, uint8_t op, const void *payload, uint32_t len) {
    if (fd < 0) return -1;
    uint8_t hdr[5];
    hdr[0] = op;
    write_be32(hdr + 1, len);
    if (send_all(fd, hdr, sizeof(hdr)) != 0) return -1;
    if (len > 0 && payload != NULL) {
        if (send_all(fd, payload, (size_t)len) != 0) return -1;
    }
    return 0;
}

static int connect_audio_bridge(void) {
    int port = get_audio_port();
    if (port < 0) {
        fprintf(stderr, "[spoticast-pulse] SPOTICAST_AUDIO_PORT is not set\n");
        return -1;
    }

    int fd = socket(AF_INET, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (fd < 0) return -1;

    int nodelay = 1;
    setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &nodelay, sizeof(nodelay));

    int sndbuf = 512 * 1024;
    setsockopt(fd, SOL_SOCKET, SO_SNDBUF, &sndbuf, sizeof(sndbuf));

    struct sockaddr_in addr;
    memset(&addr, 0, sizeof(addr));
    addr.sin_family = AF_INET;
    addr.sin_port = htons((uint16_t)port);
    addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);

    if (connect(fd, (struct sockaddr *)&addr, sizeof(addr)) != 0) {
        fprintf(stderr, "[spoticast-pulse] connect(127.0.0.1:%d) failed: %s\n",
                port, strerror(errno));
        close(fd);
        return -1;
    }
    return fd;
}

/* ---------- Callback queue & Threaded Mainloop ---------- */

typedef void (*event_fn)(void *arg);

typedef struct event_node {
    event_fn fn;
    void *arg;
    struct event_node *next;
} event_node_t;

struct pa_threaded_mainloop {
    pthread_mutex_t lock;
    pthread_cond_t cond;
    pthread_mutex_t q_lock;
    pthread_cond_t q_cond;
    event_node_t *q_head;
    event_node_t *q_tail;
    pthread_t thread;
    int started;
    int stop;
    pa_mainloop_api api;
};

static void ml_post(pa_threaded_mainloop *m, event_fn fn, void *arg) {
    if (!m || !fn) return;
    event_node_t *node = (event_node_t *)calloc(1, sizeof(*node));
    if (!node) return;
    node->fn = fn;
    node->arg = arg;

    pthread_mutex_lock(&m->q_lock);
    if (m->q_tail) {
        m->q_tail->next = node;
    } else {
        m->q_head = node;
    }
    m->q_tail = node;
    pthread_cond_signal(&m->q_cond);
    pthread_mutex_unlock(&m->q_lock);
}

static void *ml_thread_main(void *arg) {
    pa_threaded_mainloop *m = (pa_threaded_mainloop *)arg;
    for (;;) {
        pthread_mutex_lock(&m->q_lock);
        while (!m->q_head && !m->stop) {
            pthread_cond_wait(&m->q_cond, &m->q_lock);
        }
        if (m->stop && !m->q_head) {
            pthread_mutex_unlock(&m->q_lock);
            break;
        }
        event_node_t *node = m->q_head;
        m->q_head = node->next;
        if (!m->q_head) m->q_tail = NULL;
        pthread_mutex_unlock(&m->q_lock);

        pthread_mutex_lock(&m->lock);
        node->fn(node->arg);
        pthread_cond_broadcast(&m->cond);
        pthread_mutex_unlock(&m->lock);

        free(node);
    }
    return NULL;
}

pa_threaded_mainloop *pa_threaded_mainloop_new(void) {
    pa_threaded_mainloop *m = (pa_threaded_mainloop *)calloc(1, sizeof(*m));
    if (!m) return NULL;

    pthread_mutexattr_t attr;
    pthread_mutexattr_init(&attr);
    pthread_mutexattr_settype(&attr, PTHREAD_MUTEX_RECURSIVE);
    pthread_mutex_init(&m->lock, &attr);
    pthread_mutexattr_destroy(&attr);

    pthread_cond_init(&m->cond, NULL);
    pthread_mutex_init(&m->q_lock, NULL);
    pthread_cond_init(&m->q_cond, NULL);
    m->api.userdata = m;
    return m;
}

void pa_threaded_mainloop_free(pa_threaded_mainloop *m) {
    if (!m) return;
    pa_threaded_mainloop_stop(m);

    pthread_mutex_lock(&m->q_lock);
    event_node_t *cur = m->q_head;
    while (cur) {
        event_node_t *nxt = cur->next;
        free(cur);
        cur = nxt;
    }
    m->q_head = m->q_tail = NULL;
    pthread_mutex_unlock(&m->q_lock);

    pthread_cond_destroy(&m->q_cond);
    pthread_mutex_destroy(&m->q_lock);
    pthread_cond_destroy(&m->cond);
    pthread_mutex_destroy(&m->lock);
    free(m);
}

int pa_threaded_mainloop_start(pa_threaded_mainloop *m) {
    if (!m) return -1;
    if (m->started) return 0;
    m->stop = 0;
    if (pthread_create(&m->thread, NULL, ml_thread_main, m) != 0) {
        return -1;
    }
    m->started = 1;
    return 0;
}

void pa_threaded_mainloop_stop(pa_threaded_mainloop *m) {
    if (!m || !m->started) return;
    pthread_mutex_lock(&m->q_lock);
    m->stop = 1;
    pthread_cond_broadcast(&m->q_cond);
    pthread_mutex_unlock(&m->q_lock);

    if (!pthread_equal(pthread_self(), m->thread)) {
        pthread_join(m->thread, NULL);
    }
    m->started = 0;
}

void pa_threaded_mainloop_lock(pa_threaded_mainloop *m) {
    if (!m) return;
    pthread_mutex_lock(&m->lock);
}

void pa_threaded_mainloop_unlock(pa_threaded_mainloop *m) {
    if (!m) return;
    pthread_mutex_unlock(&m->lock);
}

void pa_threaded_mainloop_wait(pa_threaded_mainloop *m) {
    if (!m) return;
    pthread_cond_wait(&m->cond, &m->lock);
}

void pa_threaded_mainloop_signal(pa_threaded_mainloop *m, int wait_for_accept) {
    (void)wait_for_accept;
    if (!m) return;
    pthread_cond_broadcast(&m->cond);
}

pa_mainloop_api *pa_threaded_mainloop_get_api(pa_threaded_mainloop *m) {
    if (!m) return NULL;
    return &m->api;
}

/* ---------- Operation ---------- */

struct pa_operation {
    int refcount;
    pa_operation_state_t state;
};

static pa_operation *op_new(void) {
    pa_operation *o = (pa_operation *)calloc(1, sizeof(*o));
    if (!o) return NULL;
    o->refcount = 1;
    o->state = PA_OPERATION_RUNNING;
    return o;
}

static void op_ref(pa_operation *o) {
    if (o) __sync_fetch_and_add(&o->refcount, 1);
}

pa_operation_state_t pa_operation_get_state(const pa_operation *o) {
    if (!o) return PA_OPERATION_CANCELLED;
    return o->state;
}

void pa_operation_unref(pa_operation *o) {
    if (!o) return;
    if (__sync_sub_and_fetch(&o->refcount, 1) == 0) {
        free(o);
    }
}

/* ---------- Proplist ---------- */

struct pa_proplist {
    int dummy;
};

pa_proplist *pa_proplist_new(void) {
    return (pa_proplist *)calloc(1, sizeof(pa_proplist));
}

void pa_proplist_free(pa_proplist *p) {
    free(p);
}

int pa_proplist_sets(pa_proplist *p, const char *key, const char *value) {
    (void)p;
    (void)key;
    (void)value;
    return 0;
}

/* ---------- Volume & Time Helpers ---------- */

pa_volume_t pa_cvolume_avg(const pa_cvolume *a) {
    if (!a || a->channels == 0) return PA_VOLUME_NORM;
    uint64_t sum = 0;
    for (uint8_t i = 0; i < a->channels && i < PA_CHANNELS_MAX; i++) {
        sum += a->values[i];
    }
    return (pa_volume_t)(sum / a->channels);
}

pa_cvolume *pa_cvolume_set(pa_cvolume *a, unsigned channels, pa_volume_t v) {
    if (!a) return NULL;
    if (channels > PA_CHANNELS_MAX) channels = PA_CHANNELS_MAX;
    a->channels = (uint8_t)channels;
    for (unsigned i = 0; i < channels; i++) {
        a->values[i] = v;
    }
    return a;
}

struct timeval *pa_gettimeofday(struct timeval *tv) {
    if (!tv) return NULL;
    gettimeofday(tv, NULL);
    return tv;
}

pa_usec_t pa_timeval_diff(const struct timeval *a, const struct timeval *b) {
    if (!a || !b) return 0;
    int64_t sec = (int64_t)a->tv_sec - (int64_t)b->tv_sec;
    int64_t usec = (int64_t)a->tv_usec - (int64_t)b->tv_usec;
    int64_t total = sec * 1000000LL + usec;
    return (total < 0) ? 0 : (pa_usec_t)total;
}

size_t pa_usec_to_bytes(pa_usec_t t, const pa_sample_spec *spec) {
    if (!spec || spec->rate == 0 || spec->channels == 0) return 0;
    size_t fs = frame_size_for_spec(spec);
    uint64_t frames = (t * (uint64_t)spec->rate) / 1000000ULL;
    return (size_t)(frames * (uint64_t)fs);
}

const char *pa_strerror(int error) {
    switch (error) {
        case PA_OK: return "OK";
        case PA_ERR_ACCESS: return "Access denied";
        case PA_ERR_INVALID: return "Invalid argument";
        case PA_ERR_EXIST: return "Entity exists";
        case PA_ERR_NOENTITY: return "No such entity";
        case PA_ERR_CONNECTIONREFUSED: return "Connection refused";
        case PA_ERR_IO: return "I/O error";
        case PA_ERR_BADSTATE: return "Bad state";
        case PA_ERR_INTERNAL: return "Internal error";
        default: return "PulseAudio shim error";
    }
}

/* ---------- Context ---------- */

struct pa_context {
    int refcount;
    pa_threaded_mainloop *ml;
    char *name;
    pa_context_state_t state;
    int err;
    pa_context_notify_cb_t state_cb;
    void *state_userdata;
    pa_context_subscribe_cb_t sub_cb;
    void *sub_userdata;
    pa_subscription_mask_t sub_mask;
    pa_cvolume volume;
    pa_stream *active_stream;
    pthread_mutex_t mu;
};

struct pa_stream {
    int refcount;
    pa_context *ctx;
    char *name;
    pa_sample_spec ss;
    pa_channel_map map;
    int has_map;
    pa_stream_state_t state;
    pa_stream_notify_cb_t state_cb;
    void *state_userdata;
    pa_stream_notify_cb_t underflow_cb;
    void *underflow_userdata;
    pa_stream_notify_cb_t started_cb;
    void *started_userdata;
    int fd;
    pthread_mutex_t io_mu;
    int corked;
    int started_sent;
    int64_t write_index;
    int64_t read_index;
    int64_t play_anchor_read_index;
    uint64_t play_anchor_mono_us;
    uint64_t bytes_per_sec;
    uint64_t last_tick_mono_us;
    pa_timing_info timing;
};

static void ctx_ref(pa_context *c) {
    if (c) __sync_fetch_and_add(&c->refcount, 1);
}

static void stream_ref(pa_stream *s) {
    if (s) __sync_fetch_and_add(&s->refcount, 1);
}

static void send_volume_to_stream(pa_stream *s, pa_volume_t vol) {
    if (!s) return;
    pthread_mutex_lock(&s->io_mu);
    if (s->fd >= 0) {
        uint8_t payload[4];
        write_be32(payload, (uint32_t)vol);
        send_frame(s->fd, OP_VOLUME, payload, sizeof(payload));
    }
    pthread_mutex_unlock(&s->io_mu);
}

typedef struct {
    pa_context *ctx;
    pa_context_state_t new_state;
} ctx_state_ev_t;

static void fire_ctx_state(void *arg) {
    ctx_state_ev_t *ev = (ctx_state_ev_t *)arg;
    pa_context *c = ev->ctx;
    c->state = ev->new_state;
    if (c->state_cb) {
        c->state_cb(c, c->state_userdata);
    }
    pa_context_unref(c);
    free(ev);
}

static void ctx_queue_state(pa_context *c, pa_context_state_t st) {
    if (!c || !c->ml) return;
    ctx_state_ev_t *ev = (ctx_state_ev_t *)calloc(1, sizeof(*ev));
    if (!ev) return;
    ctx_ref(c);
    ev->ctx = c;
    ev->new_state = st;
    ml_post(c->ml, fire_ctx_state, ev);
}

pa_context *pa_context_new(pa_mainloop_api *mainloop, const char *name) {
    if (!mainloop || !mainloop->userdata) return NULL;
    pa_context *c = (pa_context *)calloc(1, sizeof(*c));
    if (!c) return NULL;
    c->refcount = 1;
    c->ml = (pa_threaded_mainloop *)mainloop->userdata;
    c->name = strdup(name ? name : "soloist");
    c->state = PA_CONTEXT_UNCONNECTED;
    c->err = PA_OK;
    pa_cvolume_set(&c->volume, 2, PA_VOLUME_NORM);
    pthread_mutex_init(&c->mu, NULL);
    return c;
}

void pa_context_unref(pa_context *c) {
    if (!c) return;
    if (__sync_sub_and_fetch(&c->refcount, 1) == 0) {
        pthread_mutex_destroy(&c->mu);
        free(c->name);
        free(c);
    }
}

void pa_context_set_state_callback(pa_context *c, pa_context_notify_cb_t cb, void *userdata) {
    if (!c) return;
    c->state_cb = cb;
    c->state_userdata = userdata;
}

void pa_context_set_subscribe_callback(pa_context *c, pa_context_subscribe_cb_t cb, void *userdata) {
    if (!c) return;
    c->sub_cb = cb;
    c->sub_userdata = userdata;
}

int pa_context_connect(pa_context *c, const char *server, pa_context_flags_t flags,
                       const pa_spawn_api *api) {
    (void)server;
    (void)flags;
    (void)api;
    if (!c) return -1;
    fprintf(stderr, "[spoticast-pulse] pa_context_connect(server=%s)\n", server ? server : "(default)");
    c->err = PA_OK;
    c->state = PA_CONTEXT_CONNECTING;
    ctx_queue_state(c, PA_CONTEXT_READY);
    return 0;
}

void pa_context_disconnect(pa_context *c) {
    if (!c) return;
    c->state = PA_CONTEXT_TERMINATED;
    if (c->state_cb) {
        c->state_cb(c, c->state_userdata);
    }
}

pa_context_state_t pa_context_get_state(const pa_context *c) {
    if (!c) return PA_CONTEXT_FAILED;
    return c->state;
}

int pa_context_errno(const pa_context *c) {
    if (!c) return PA_ERR_INVALID;
    return c->err;
}

typedef struct {
    pa_context *ctx;
    pa_operation *op;
    pa_context_success_cb_t cb;
    void *userdata;
    int notify_vol_change;
} ctx_success_ev_t;

static void fire_ctx_success(void *arg) {
    ctx_success_ev_t *ev = (ctx_success_ev_t *)arg;
    ev->op->state = PA_OPERATION_DONE;
    if (ev->cb) {
        ev->cb(ev->ctx, 1, ev->userdata);
    }
    if (ev->notify_vol_change && ev->ctx->sub_cb &&
        (ev->ctx->sub_mask & PA_SUBSCRIPTION_MASK_SINK_INPUT)) {
        ev->ctx->sub_cb(
            ev->ctx,
            (pa_subscription_event_type_t)(PA_SUBSCRIPTION_EVENT_SINK_INPUT | PA_SUBSCRIPTION_EVENT_CHANGE),
            VIRTUAL_SINK_INPUT_INDEX,
            ev->ctx->sub_userdata);
    }
    pa_operation_unref(ev->op);
    pa_context_unref(ev->ctx);
    free(ev);
}

pa_operation *pa_context_subscribe(pa_context *c, pa_subscription_mask_t m,
                                   pa_context_success_cb_t cb, void *userdata) {
    if (!c) return NULL;
    c->sub_mask = m;
    pa_operation *op = op_new();
    if (!op) return NULL;
    ctx_success_ev_t *ev = (ctx_success_ev_t *)calloc(1, sizeof(*ev));
    if (!ev) {
        op->state = PA_OPERATION_DONE;
        return op;
    }
    ctx_ref(c);
    op_ref(op);
    ev->ctx = c;
    ev->op = op;
    ev->cb = cb;
    ev->userdata = userdata;
    ml_post(c->ml, fire_ctx_success, ev);
    return op;
}

typedef struct {
    pa_context *ctx;
    pa_operation *op;
    pa_sink_input_info_cb_t cb;
    void *userdata;
} sink_info_ev_t;

static void fire_sink_input_info(void *arg) {
    sink_info_ev_t *ev = (sink_info_ev_t *)arg;
    pa_context *c = ev->ctx;
    if (ev->cb) {
        pa_sink_input_info info;
        memset(&info, 0, sizeof(info));
        info.index = VIRTUAL_SINK_INPUT_INDEX;
        info.name = c->name ? c->name : "Spotify Soloist";
        info.owner_module = PA_INVALID_INDEX;
        info.client = 1;
        info.sink = VIRTUAL_SINK_INDEX;
        if (c->active_stream) {
            info.sample_spec = c->active_stream->ss;
            info.channel_map = c->active_stream->map;
            info.corked = c->active_stream->corked;
        } else {
            info.sample_spec.format = PA_SAMPLE_FLOAT32LE;
            info.sample_spec.rate = 44100;
            info.sample_spec.channels = 2;
            init_channel_map(&info.channel_map, 2);
            info.corked = 1;
        }
        pthread_mutex_lock(&c->mu);
        info.volume = c->volume;
        pthread_mutex_unlock(&c->mu);
        info.has_volume = 1;
        info.volume_writable = 1;
        info.mute = 0;

        ev->cb(c, &info, 0, ev->userdata);
        ev->cb(c, NULL, 1, ev->userdata);
    }
    ev->op->state = PA_OPERATION_DONE;
    pa_operation_unref(ev->op);
    pa_context_unref(c);
    free(ev);
}

pa_operation *pa_context_get_sink_input_info(pa_context *c, uint32_t idx,
                                             pa_sink_input_info_cb_t cb, void *userdata) {
    (void)idx;
    if (!c) return NULL;
    pa_operation *op = op_new();
    if (!op) return NULL;
    sink_info_ev_t *ev = (sink_info_ev_t *)calloc(1, sizeof(*ev));
    if (!ev) {
        op->state = PA_OPERATION_DONE;
        return op;
    }
    ctx_ref(c);
    op_ref(op);
    ev->ctx = c;
    ev->op = op;
    ev->cb = cb;
    ev->userdata = userdata;
    ml_post(c->ml, fire_sink_input_info, ev);
    return op;
}

pa_operation *pa_context_set_sink_input_volume(pa_context *c, uint32_t idx,
                                                 const pa_cvolume *volume,
                                                 pa_context_success_cb_t cb, void *userdata) {
    (void)idx;
    if (!c || !volume) return NULL;
    pthread_mutex_lock(&c->mu);
    c->volume = *volume;
    pa_stream *stream = c->active_stream;
    pa_volume_t avg = pa_cvolume_avg(volume);
    pthread_mutex_unlock(&c->mu);

    if (stream) {
        send_volume_to_stream(stream, avg);
    }

    pa_operation *op = op_new();
    if (!op) return NULL;
    ctx_success_ev_t *ev = (ctx_success_ev_t *)calloc(1, sizeof(*ev));
    if (!ev) {
        op->state = PA_OPERATION_DONE;
        return op;
    }
    ctx_ref(c);
    op_ref(op);
    ev->ctx = c;
    ev->op = op;
    ev->cb = cb;
    ev->userdata = userdata;
    ev->notify_vol_change = 1;
    ml_post(c->ml, fire_ctx_success, ev);
    return op;
}

/* ---------- Stream ---------- */

static void stream_reanchor_locked(pa_stream *s) {
    uint64_t now = now_mono_us();
    s->play_anchor_mono_us = now;
    s->play_anchor_read_index = s->read_index;
    s->last_tick_mono_us = now;
}

static void stream_advance_clock_locked(pa_stream *s) {
    uint64_t now = now_mono_us();
    if (s->play_anchor_mono_us == 0) {
        stream_reanchor_locked(s);
        return;
    }
    s->last_tick_mono_us = now;
    if (!s->corked && s->state == PA_STREAM_READY && s->bytes_per_sec > 0) {
        uint64_t elapsed_us = (now > s->play_anchor_mono_us) ? (now - s->play_anchor_mono_us) : 0;
        uint64_t whole_sec = elapsed_us / 1000000ULL;
        uint64_t rem_us = elapsed_us % 1000000ULL;
        int64_t delta = (int64_t)(whole_sec * s->bytes_per_sec +
                                  (rem_us * s->bytes_per_sec) / 1000000ULL);
        int64_t next_read = s->play_anchor_read_index + delta;
        if (next_read >= s->write_index) {
            s->read_index = s->write_index;
            s->play_anchor_mono_us = now;
            s->play_anchor_read_index = s->read_index;
        } else {
            s->read_index = next_read;
        }
    } else {
        s->play_anchor_mono_us = now;
        s->play_anchor_read_index = s->read_index;
    }
}

static void stream_update_timing_locked(pa_stream *s) {
    stream_advance_clock_locked(s);
    memset(&s->timing, 0, sizeof(s->timing));
    gettimeofday(&s->timing.timestamp, NULL);
    s->timing.synchronized_clocks = 1;
    int64_t buffered = s->write_index - s->read_index;
    if (buffered < 0) buffered = 0;
    if (s->bytes_per_sec > 0) {
        s->timing.sink_usec = (pa_usec_t)(((uint64_t)buffered * 1000000ULL) / s->bytes_per_sec);
    }
    s->timing.transport_usec = 2000;
    s->timing.playing = s->corked ? 0 : 1;
    s->timing.write_index_corrupt = 0;
    s->timing.write_index = s->write_index;
    s->timing.read_index_corrupt = 0;
    s->timing.read_index = s->read_index;
    s->timing.configured_sink_usec = DEFAULT_TARGET_BUF_US;
    s->timing.since_underrun = 0;
}

typedef struct {
    pa_stream *s;
    pa_stream_state_t new_state;
} stream_state_ev_t;

static void fire_stream_state(void *arg) {
    stream_state_ev_t *ev = (stream_state_ev_t *)arg;
    pa_stream *s = ev->s;
    s->state = ev->new_state;
    if (s->state_cb) {
        s->state_cb(s, s->state_userdata);
    }
    pa_stream_unref(s);
    free(ev);
}

static void stream_queue_state(pa_stream *s, pa_stream_state_t st) {
    if (!s || !s->ctx || !s->ctx->ml) return;
    stream_state_ev_t *ev = (stream_state_ev_t *)calloc(1, sizeof(*ev));
    if (!ev) return;
    stream_ref(s);
    ev->s = s;
    ev->new_state = st;
    ml_post(s->ctx->ml, fire_stream_state, ev);
}

typedef struct {
    pa_stream *s;
    pa_operation *op;
    pa_stream_success_cb_t cb;
    void *userdata;
    int is_timing;
} stream_success_ev_t;

static void fire_stream_success(void *arg) {
    stream_success_ev_t *ev = (stream_success_ev_t *)arg;
    if (ev->is_timing) {
        pthread_mutex_lock(&ev->s->io_mu);
        stream_update_timing_locked(ev->s);
        pthread_mutex_unlock(&ev->s->io_mu);
    }
    ev->op->state = PA_OPERATION_DONE;
    if (ev->cb) {
        ev->cb(ev->s, 1, ev->userdata);
    }
    pa_operation_unref(ev->op);
    pa_stream_unref(ev->s);
    free(ev);
}

typedef struct {
    pa_stream *s;
} stream_notify_ev_t;

static void fire_stream_started(void *arg) {
    stream_notify_ev_t *ev = (stream_notify_ev_t *)arg;
    if (ev->s->started_cb) {
        ev->s->started_cb(ev->s, ev->s->started_userdata);
    }
    pa_stream_unref(ev->s);
    free(ev);
}

pa_stream *pa_stream_new_with_proplist(pa_context *c, const char *name,
                                       const pa_sample_spec *ss,
                                       const pa_channel_map *map,
                                       pa_proplist *p) {
    (void)p;
    if (!c || !ss) return NULL;
    pa_stream *s = (pa_stream *)calloc(1, sizeof(*s));
    if (!s) return NULL;
    s->refcount = 1;
    ctx_ref(c);
    s->ctx = c;
    s->name = strdup(name ? name : "soloist-playback");
    s->ss = *ss;
    if (map) {
        s->map = *map;
        s->has_map = 1;
    } else {
        init_channel_map(&s->map, ss->channels);
        s->has_map = 1;
    }
    s->state = PA_STREAM_UNCONNECTED;
    s->fd = -1;
    s->corked = 1;
    s->bytes_per_sec = bytes_per_sec_for_spec(ss);
    pthread_mutex_init(&s->io_mu, NULL);
    return s;
}

pa_stream *pa_stream_new(pa_context *c, const char *name,
                         const pa_sample_spec *ss,
                         const pa_channel_map *map) {
    return pa_stream_new_with_proplist(c, name, ss, map, NULL);
}

void pa_stream_unref(pa_stream *s) {
    if (!s) return;
    if (__sync_sub_and_fetch(&s->refcount, 1) == 0) {
        pthread_mutex_lock(&s->io_mu);
        if (s->fd >= 0) {
            send_frame(s->fd, OP_CLOSE, NULL, 0);
            close(s->fd);
            s->fd = -1;
        }
        pthread_mutex_unlock(&s->io_mu);
        if (s->ctx) {
            pthread_mutex_lock(&s->ctx->mu);
            if (s->ctx->active_stream == s) s->ctx->active_stream = NULL;
            pthread_mutex_unlock(&s->ctx->mu);
            pa_context_unref(s->ctx);
        }
        pthread_mutex_destroy(&s->io_mu);
        free(s->name);
        free(s);
    }
}

void pa_stream_set_state_callback(pa_stream *s, pa_stream_notify_cb_t cb, void *userdata) {
    if (!s) return;
    s->state_cb = cb;
    s->state_userdata = userdata;
}

void pa_stream_set_started_callback(pa_stream *s, pa_stream_notify_cb_t cb, void *userdata) {
    if (!s) return;
    s->started_cb = cb;
    s->started_userdata = userdata;
}

void pa_stream_set_underflow_callback(pa_stream *s, pa_stream_notify_cb_t cb, void *userdata) {
    if (!s) return;
    s->underflow_cb = cb;
    s->underflow_userdata = userdata;
}

int pa_stream_connect_playback(pa_stream *s, const char *dev,
                               const pa_buffer_attr *attr,
                               pa_stream_flags_t flags,
                               const pa_cvolume *volume,
                               pa_stream *sync_stream) {
    (void)dev;
    (void)attr;
    (void)sync_stream;
    if (!s || !s->ctx) return -1;

    int fd = connect_audio_bridge();
    if (fd < 0) {
        s->ctx->err = PA_ERR_CONNECTIONREFUSED;
        stream_queue_state(s, PA_STREAM_FAILED);
        return -1;
    }

    uint8_t open_payload[6];
    write_be32(open_payload, (uint32_t)s->ss.rate);
    open_payload[4] = (uint8_t)s->ss.channels;
    open_payload[5] = (uint8_t)s->ss.format;

    if (send_frame(fd, OP_OPEN, open_payload, sizeof(open_payload)) != 0) {
        close(fd);
        s->ctx->err = PA_ERR_IO;
        stream_queue_state(s, PA_STREAM_FAILED);
        return -1;
    }

    pa_volume_t init_vol;
    pthread_mutex_lock(&s->ctx->mu);
    if (volume) {
        s->ctx->volume = *volume;
    }
    init_vol = pa_cvolume_avg(&s->ctx->volume);
    s->ctx->active_stream = s;
    pthread_mutex_unlock(&s->ctx->mu);

    uint8_t vol_payload[4];
    write_be32(vol_payload, (uint32_t)init_vol);
    send_frame(fd, OP_VOLUME, vol_payload, sizeof(vol_payload));

    int start_corked = (flags & PA_STREAM_START_CORKED) ? 1 : 0;
    uint8_t cork_payload[1] = { (uint8_t)start_corked };
    send_frame(fd, OP_CORK, cork_payload, 1);

    pthread_mutex_lock(&s->io_mu);
    if (s->fd >= 0) close(s->fd);
    s->fd = fd;
    s->corked = start_corked;
    s->write_index = 0;
    s->read_index = 0;
    s->started_sent = 0;
    stream_reanchor_locked(s);
    stream_update_timing_locked(s);
    pthread_mutex_unlock(&s->io_mu);

    fprintf(stderr, "[spoticast-pulse] pa_stream_connect_playback(rate=%u, ch=%u, fmt=%d, flags=0x%x)\n",
            s->ss.rate, (unsigned)s->ss.channels, (int)s->ss.format, (unsigned)flags);
    s->state = PA_STREAM_CREATING;
    stream_queue_state(s, PA_STREAM_READY);
    return 0;
}

int pa_stream_disconnect(pa_stream *s) {
    if (!s) return -1;
    pthread_mutex_lock(&s->io_mu);
    if (s->fd >= 0) {
        send_frame(s->fd, OP_CLOSE, NULL, 0);
        close(s->fd);
        s->fd = -1;
    }
    s->state = PA_STREAM_TERMINATED;
    pthread_mutex_unlock(&s->io_mu);

    if (s->state_cb) {
        s->state_cb(s, s->state_userdata);
    }
    return 0;
}

pa_stream_state_t pa_stream_get_state(const pa_stream *s) {
    if (!s) return PA_STREAM_FAILED;
    return s->state;
}

uint32_t pa_stream_get_index(const pa_stream *s) {
    (void)s;
    return VIRTUAL_SINK_INPUT_INDEX;
}

int pa_stream_is_corked(const pa_stream *s) {
    if (!s) return 1;
    return s->corked;
}

size_t pa_stream_writable_size(const pa_stream *s) {
    if (!s || s->state != PA_STREAM_READY) return 0;
    pa_stream *ms = (pa_stream *)s;
    pthread_mutex_lock(&ms->io_mu);
    stream_advance_clock_locked(ms);
    uint64_t target_bytes = (DEFAULT_TARGET_BUF_US * ms->bytes_per_sec) / 1000000ULL;
    size_t fs = frame_size_for_spec(&ms->ss);
    if (target_bytes < 16384) target_bytes = 16384;
    int64_t buffered = ms->write_index - ms->read_index;
    if (buffered < 0) buffered = 0;
    size_t writable = 0;
    if ((uint64_t)buffered < target_bytes) {
        writable = (size_t)(target_bytes - (uint64_t)buffered);
        if (fs > 0) writable -= (writable % fs);
    }
    pthread_mutex_unlock(&ms->io_mu);
    return writable;
}

int pa_stream_write(pa_stream *s, const void *data, size_t nbytes,
                    pa_free_cb_t free_cb, int64_t offset,
                    pa_seek_mode_t seek) {
    (void)offset;
    (void)seek;
    if (!s || !data) {
        if (free_cb && data) free_cb((void *)data);
        return -1;
    }

    int rc = 0;
    int fire_started = 0;
    pthread_mutex_lock(&s->io_mu);
    if (s->fd >= 0 && nbytes > 0) {
        stream_advance_clock_locked(s);
        if (send_frame(s->fd, OP_WRITE, data, (uint32_t)nbytes) != 0) {
            fprintf(stderr, "[spoticast-pulse] send_frame failed: %s\n", strerror(errno));
            close(s->fd);
            s->fd = -1;
            rc = -1;
        } else {
            int64_t prev_write = s->write_index;
            s->write_index += (int64_t)nbytes;
            if (prev_write == 0) {
                fprintf(stderr, "[spoticast-pulse] first pa_stream_write(%zu bytes, corked=%d)\n",
                        nbytes, s->corked);
            }
            if (!s->started_sent && !s->corked) {
                s->started_sent = 1;
                fire_started = 1;
            }
        }
    }
    pthread_mutex_unlock(&s->io_mu);

    if (free_cb) {
        free_cb((void *)data);
    }

    if (fire_started && s->started_cb && s->ctx && s->ctx->ml) {
        stream_notify_ev_t *ev = (stream_notify_ev_t *)calloc(1, sizeof(*ev));
        if (ev) {
            stream_ref(s);
            ev->s = s;
            ml_post(s->ctx->ml, fire_stream_started, ev);
        }
    }
    return rc;
}

pa_operation *pa_stream_cork(pa_stream *s, int b,
                             pa_stream_success_cb_t cb, void *userdata) {
    if (!s) return NULL;
    int fire_started = 0;
    pthread_mutex_lock(&s->io_mu);
    stream_advance_clock_locked(s);
    s->corked = b ? 1 : 0;
    stream_reanchor_locked(s);
    fprintf(stderr, "[spoticast-pulse] pa_stream_cork(%d)\n", s->corked);
    if (s->fd >= 0) {
        uint8_t payload[1] = { (uint8_t)s->corked };
        send_frame(s->fd, OP_CORK, payload, 1);
    }
    if (!s->corked && s->write_index > s->read_index && !s->started_sent) {
        s->started_sent = 1;
        fire_started = 1;
    }
    pthread_mutex_unlock(&s->io_mu);

    if (fire_started && s->started_cb && s->ctx && s->ctx->ml) {
        stream_notify_ev_t *sev = (stream_notify_ev_t *)calloc(1, sizeof(*sev));
        if (sev) {
            stream_ref(s);
            sev->s = s;
            ml_post(s->ctx->ml, fire_stream_started, sev);
        }
    }

    pa_operation *op = op_new();
    if (!op) return NULL;
    stream_success_ev_t *ev = (stream_success_ev_t *)calloc(1, sizeof(*ev));
    if (!ev) {
        op->state = PA_OPERATION_DONE;
        return op;
    }
    stream_ref(s);
    op_ref(op);
    ev->s = s;
    ev->op = op;
    ev->cb = cb;
    ev->userdata = userdata;
    ml_post(s->ctx->ml, fire_stream_success, ev);
    return op;
}

pa_operation *pa_stream_flush(pa_stream *s,
                              pa_stream_success_cb_t cb, void *userdata) {
    if (!s) return NULL;
    pthread_mutex_lock(&s->io_mu);
    s->read_index = s->write_index;
    stream_reanchor_locked(s);
    s->started_sent = 0;
    if (s->fd >= 0) {
        send_frame(s->fd, OP_FLUSH, NULL, 0);
    }
    pthread_mutex_unlock(&s->io_mu);

    pa_operation *op = op_new();
    if (!op) return NULL;
    stream_success_ev_t *ev = (stream_success_ev_t *)calloc(1, sizeof(*ev));
    if (!ev) {
        op->state = PA_OPERATION_DONE;
        return op;
    }
    stream_ref(s);
    op_ref(op);
    ev->s = s;
    ev->op = op;
    ev->cb = cb;
    ev->userdata = userdata;
    ml_post(s->ctx->ml, fire_stream_success, ev);
    return op;
}

pa_operation *pa_stream_update_timing_info(pa_stream *s,
                                           pa_stream_success_cb_t cb,
                                           void *userdata) {
    if (!s) return NULL;
    pa_operation *op = op_new();
    if (!op) return NULL;
    stream_success_ev_t *ev = (stream_success_ev_t *)calloc(1, sizeof(*ev));
    if (!ev) {
        op->state = PA_OPERATION_DONE;
        return op;
    }
    stream_ref(s);
    op_ref(op);
    ev->s = s;
    ev->op = op;
    ev->cb = cb;
    ev->userdata = userdata;
    ev->is_timing = 1;
    ml_post(s->ctx->ml, fire_stream_success, ev);
    return op;
}

const pa_timing_info *pa_stream_get_timing_info(pa_stream *s) {
    if (!s) return NULL;
    pthread_mutex_lock(&s->io_mu);
    stream_update_timing_locked(s);
    pthread_mutex_unlock(&s->io_mu);
    return &s->timing;
}
