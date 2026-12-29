// Hook on -[CCDirector drawScene], on the game thread. In battle the grid and the player's slugs
// are not drawn on the top screen: a second pass draws them on the bottom screen.
#include <EGL/egl.h>
#include <GLES2/gl2.h>
#include <android/log.h>
#include <android/native_window_jni.h>
#include <dlfcn.h>
#include <jni.h>
#include <pthread.h>
#include <math.h>
#include <stdio.h>
#include <string.h>
#include <time.h>
#define LOG(...) __android_log_print(ANDROID_LOG_INFO, "SLUGPATCH", __VA_ARGS__)

typedef void *id;
typedef struct { float x, y; } P2;
static id (*getClass)(const char *), (*sel)(const char *), (*objClass)(id), (*getMethod)(id, id), (*getImp)(id, id), (*setImp)(id, id);
static const char *(*className)(id);
static void (*orig)(id, id);
static signed char (*addMethod)(id, id, id, const char *);

#define CALL(ret, o, name, ...) ((ret (*)(id, id, ##__VA_ARGS__)) getImp(objClass(o), sel(name)))

typedef struct { float px, py, pw, ph, wx, wy, k; } Region; // bottom pixels (y from the top), world origin, pixels per unit
static struct { float battle, winW, winH, gx, gy, pitch, rows, cols, nAbil, abil[12]; Region a, g; } st;
#define MAXB 40
static struct { float n; struct { float x, y, w, h, card; } b[MAXB]; } menu; // visible buttons, world coordinates
static int modal, tick;
static int cardStep, cardGoal = -1, cardFrames; // steps requested by the gamepad, card to centre
static id (*getIvar)(id, const char *);
static int (*ivarOffset)(id);
// bottom screen backgrounds: the game's own artwork; fx 0 sparkles, 1 embers, 2 snow
static const struct { const char *file; int fx; } BACKS[] = {{"chapter11_panel_1", 0}, {"chapter10_scene5", 1}, {"chapter3bonuspost", 0},
    {"chapter8_scene6", 1}, {"chapter9_scene3", 0}, {"chapter9_scene2", 2}, {"chapter8_scene4", 0}};
static id menuBack, menuFx;
static int backWant, backHave = -1, live = 1;
static float backPan, backTime;
static char events[512], earned[4096] = ";"; // events for Java separated by ';', achievements already earned
static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static ANativeWindow *window, *bound;
static EGLSurface surface = EGL_NO_SURFACE;
static id hideGrid, hideArsenal;
static void (*gridVisit)(id, id), (*arsenalVisit)(id, id);
static void (*push)(void), (*pop)(void);

static P2 world(id n, float x, float y) {
    P2 p = {x, y};
    return CALL(P2, n, "convertToWorldSpace:", P2)(n, sel("convertToWorldSpace:"), p);
}
static id children(id n) { return CALL(id, n, "children")(n, sel("children")); }
static unsigned count(id a) { return a ? CALL(unsigned, a, "count")(a, sel("count")) : 0; }
static id at(id a, unsigned i) { return CALL(id, a, "objectAtIndex:", unsigned)(a, sel("objectAtIndex:"), i); }
static int is(id n, const char *c) { return !strcmp(className(n), c); }

static int kind(id n, const char *c) {
    id k = getClass(c);
    return k && CALL(signed char, n, "isKindOfClass:", id)(n, sel("isKindOfClass:"), k);
}

static void *ivar(id n, const char *name) {
    id v = getIvar(objClass(n), name);
    return v ? (char *) n + ivarOffset(v) : 0;
}

/** Screens with a scrolling card deck: chapters and battles (BaseNavigationLayer) or adventure (CardBrowser). */
static int isDeck(id n) {
    if (!is(n, "CardBrowser") && !kind(n, "BaseNavigationLayer")) return 0;
    id *cards = ivar(n, "m_cards");
    return cards && count(*cards) > 0;
}

static id findBrowser(id n, int depth) {
    if (!n || depth > 8 || !CALL(signed char, n, "visible")(n, sel("visible"))) return 0;
    if (isDeck(n)) return n;
    id k = children(n), r = 0;
    for (unsigned i = 0; i < count(k) && !r; i++) r = findBrowser(at(k, i), depth + 1);
    return r;
}

/** Centres the next card: one press, one card, without the drag inertia. */
static void scrollCards(id director) {
    if (!cardStep && cardGoal < 0) return;
    id b = findBrowser(CALL(id, director, "runningScene")(director, sel("runningScene")), 0);
    id *cards = b ? ivar(b, "m_cards") : 0;
    float *speed = b ? ivar(b, "m_velocity") : 0;
    signed char *touching = b ? ivar(b, "m_touching") : 0;
    int n = cards ? (int) count(*cards) : 0;
    float mid = CALL(P2, director, "winSize")(director, sel("winSize")).x / 2;
    if (!n || !speed || (touching && *touching)) { cardStep = 0; cardGoal = -1; return; }
    if (cardStep) {
        if (cardGoal < 0 || cardGoal >= n) {
            float bd = 1e9;
            for (int i = 0; i < n; i++) {
                float d = world(at(*cards, i), 0, 0).x - mid;
                if (d < 0) d = -d;
                if (d < bd) { bd = d; cardGoal = i; }
            }
        }
        cardGoal += cardStep;
        if (cardGoal < 0) cardGoal = 0;
        if (cardGoal >= n) cardGoal = n - 1;
        cardStep = 0; cardFrames = 0;
    }
    if (cardGoal >= n) { cardGoal = -1; return; }
    float d = mid - world(at(*cards, cardGoal), 0, 0).x;
    *speed = 0;
    int end = (d < .5f && d > -.5f) || ++cardFrames > 40;
    if (is(b, "CardBrowser")) CALL(void, b, "dragCardsByAmountX:", float)(b, sel("dragCardsByAmountX:"), end ? d : d * .3f);
    else *speed = end ? 0 : d * .3f; // BaseNavigationLayer moves the cards by m_velocity every frame
    if (end) cardGoal = -1;
}

/** Collects visible buttons and cards; if a modal is open only its own are kept. */
static void collect(id n, int inModal, int depth, int browser) {
    if (!n || depth > 12 || !CALL(signed char, n, "visible")(n, sel("visible"))) return;
    const char *c = className(n);
    if (!strcmp(c, "AbilityArsenal") || !strcmp(c, "GameGrid")) return;
    if ((strstr(c, "Dialog") && strcmp(c, "DialogBox")) || strstr(c, "Popup")) inModal = 1;
    int card = kind(n, "BaseCard");
    if (card || (kind(n, "CCMenuItem") && CALL(signed char, n, "isEnabled")(n, sel("isEnabled")))) {
        P2 s = CALL(P2, n, "contentSize")(n, sel("contentSize")), a = world(n, 0, 0), b = world(n, s.x, s.y);
        float x = (a.x + b.x) / 2, y = (a.y + b.y) / 2, out = card ? st.winW : 0;
        if (card) { x = a.x; y = a.y; } // cards are drawn around the node origin
        if (s.x < 4 || s.y < 4 || y < 0 || y > st.winH || x < -out || x > st.winW + out) return;
        if (inModal && !modal) { modal = 1; menu.n = 0; }
        if (modal && !inModal) return;
        if (!inModal && y > st.winH - 45 && x > st.winW / 2 - 30 && x < st.winW / 2 + 30) return; // pause: START does that
        int i = (int) menu.n;
        if (i >= MAXB) return;
        menu.b[i].x = x; menu.b[i].y = y; menu.b[i].card = card && browser;
        menu.b[i].w = b.x > a.x ? b.x - a.x : a.x - b.x; menu.b[i].h = b.y > a.y ? b.y - a.y : a.y - b.y;
        menu.n++;
        return;
    }
    id k = children(n);
    for (unsigned i = 0; i < count(k); i++) collect(at(k, i), inModal, depth + 1, browser || isDeck(n));
}

static void buttons(id director) {
    menu.n = 0; modal = 0;
    id scene = CALL(id, director, "runningScene")(director, sel("runningScene"));
    collect(scene, 0, 0, 0);
    collect(CALL(id, director, "notificationNode")(director, sel("notificationNode")), 0, 0, 0);
}

static void visitGrid(id n, id cmd) { if (n != hideGrid) gridVisit(n, cmd); }
static void visitArsenal(id n, id cmd) { if (n != hideArsenal) arsenalVisit(n, cmd); }

/** Finds the grid, the player's arsenal and the background in the current scene; updates st. */
static int find(id director, id *grid, id *arsenal, id *back) {
    *grid = *arsenal = *back = 0;
    P2 win = CALL(P2, director, "winSize")(director, sel("winSize"));
    st.battle = 0; st.winW = win.x; st.winH = win.y; st.nAbil = 0;
    id scene = CALL(id, director, "runningScene")(director, sel("runningScene"));
    if (!scene || !is(scene, "GameScene")) return 0;
    id top = children(scene), game = 0;
    for (unsigned i = 0; i < count(top) && !game; i++) if (!strncmp(className(at(top, i)), "SlugGame", 8)) game = at(top, i);
    if (!game) return 0;
    id kids = children(game);
    float ax = win.x / 2;
    for (unsigned i = 0; i < count(kids); i++) {
        id n = at(kids, i);
        if (is(n, "GameGrid") && CALL(signed char, n, "visible")(n, sel("visible"))) *grid = n;
        if (is(n, "AbilityArsenal")) { P2 w = world(n, 0, 0); if (w.x < ax) { ax = w.x; *arsenal = n; } }
        if (!*back && is(n, "CCSprite")) *back = n;
    }
    if (*arsenal) {
        id b = children(*arsenal);
        for (unsigned i = 0; i < count(b) && st.nAbil < 6; i++) {
            id n = at(b, i);
            if (!is(n, "AbilityButton")) continue;
            P2 s = CALL(P2, n, "contentSize")(n, sel("contentSize")), c = world(n, s.x / 2, s.y / 2);
            int k = (int) st.nAbil++;
            st.abil[2 * k] = c.x; st.abil[2 * k + 1] = c.y;
        }
    }
    if (!*grid) return 0;
    float x0 = 1e9, y0 = 1e9, x1 = -1e9, y1 = -1e9, half = 0;
    id cells = children(*grid);
    for (unsigned i = 0; i < count(cells); i++) {
        id n = at(cells, i);
        if (!is(n, "GridCell")) continue;
        P2 s = CALL(P2, n, "contentSize")(n, sel("contentSize")), w = world(n, 0, 0), c = world(n, s.x / 2, s.y / 2);
        half = c.x - w.x;
        if (c.x < x0) x0 = c.x;
        if (c.x > x1) x1 = c.x;
        if (c.y < y0) y0 = c.y;
        if (c.y > y1) y1 = c.y;
    }
    int cols = CALL(int, *grid, "columns")(*grid, sel("columns")), rows = CALL(int, *grid, "rows")(*grid, sel("rows"));
    if (x0 > x1 || cols < 1 || rows < 1) return 0;
    st.gx = x0; st.gy = y0; st.cols = cols; st.rows = rows;
    st.pitch = cols > 1 ? (x1 - x0) / (cols - 1) : half * 2;
    st.battle = !modal;
    return 1;
}

static void place(int w, int h, int grid) {
    // slugs on the left only if present, grid centred in the remaining space
    float aw = 0;
    memset(&st.a, 0, sizeof st.a);
    if (st.nAbil > 0) {
        float x0 = 1e9, x1 = -1e9, y0 = 1e9, y1 = -1e9;
        for (int i = 0; i < st.nAbil; i++) {
            float x = st.abil[2 * i], y = st.abil[2 * i + 1];
            if (x < x0) x0 = x;
            if (x > x1) x1 = x;
            if (y < y0) y0 = y;
            if (y > y1) y1 = y;
        }
        float ww = x1 - x0 + 64, wh = y1 - y0 + 64;
        aw = w * .23f;
        st.a.k = aw / ww < h / wh ? aw / ww : h / wh;
        st.a.pw = aw; st.a.ph = h;
        st.a.wx = (x0 + x1) / 2 - aw / 2 / st.a.k; st.a.wy = (y0 + y1) / 2 - h / 2.f / st.a.k;
    }
    if (!grid) return;
    float gw = st.pitch * (st.cols + .3f), gh = st.pitch * (st.rows + .3f);
    st.g.px = aw; st.g.py = 0; st.g.pw = w - aw; st.g.ph = h;
    st.g.k = st.g.pw / gw < h / gh ? st.g.pw / gw : h / gh;
    st.g.wx = st.gx + st.pitch * (st.cols - 1) / 2 - st.g.pw / 2 / st.g.k;
    st.g.wy = st.gy + st.pitch * (st.rows - 1) / 2 - h / 2.f / st.g.k;
}

static void node(id n, const Region *r, int h) {
    int y = h - (int) (r->py + r->ph);
    glScissor((int) r->px, y, (int) r->pw, (int) r->ph);
    glViewport((int) (r->px - r->wx * r->k), (int) (y - r->wy * r->k), (int) (st.winW * r->k), (int) (st.winH * r->k));
    push();
    CALL(void, n, "transformAncestors")(n, sel("transformAncestors"));
    CALL(void, n, "visit")(n, sel("visit"));
    pop();
}

static id str(const char *s) { id c = getClass("NSString"); return CALL(id, c, "stringWithUTF8String:", const char *)(c, sel("stringWithUTF8String:"), s); }

static void loadBack(void) {
    if (backHave == backWant) return;
    backHave = backWant;
    if (menuBack) CALL(void, menuBack, "release")(menuBack, sel("release"));
    if (menuFx) CALL(void, menuFx, "release")(menuFx, sel("release"));
    menuBack = menuFx = 0;
    id tc = getClass("CCTextureCache"), cache = CALL(id, tc, "sharedTextureCache")(tc, sel("sharedTextureCache"));
    CALL(void, cache, "removeUnusedTextures")(cache, sel("removeUnusedTextures"));
    char f[128];
    snprintf(f, sizeof f, "textures/cutscenes/%s.jpg", BACKS[backHave].file);
    id c = getClass("CCSprite");
    menuBack = CALL(id, c, "spriteWithFile:", id)(c, sel("spriteWithFile:"), str(f));
    if (!menuBack) { LOG("missing background %s", f); return; }
    CALL(id, menuBack, "retain")(menuBack, sel("retain"));
    int fx = BACKS[backHave].fx;
    c = getClass("CCParticleSystemQuad");
    id n = c ? CALL(id, c, "particleWithFile:", id)(c, sel("particleWithFile:"), str(fx == 2 ? "particles/cavern_screen_snowflake_particles.plist"
        : fx == 1 ? "particles/cavern_card_heavy_dust_particles.plist" : "particles/cavern_screen_sparkle_particles.plist")) : 0;
    if (!n) { LOG("missing effect"); return; }
    menuFx = CALL(id, n, "retain")(n, sel("retain"));
    P2 zero = {0, 0}, pos = {st.winW / 2, fx == 1 ? -10 : st.winH + 15}, var = {st.winW / 2, 0};
    CALL(void, n, "setSourcePosition:", P2)(n, sel("setSourcePosition:"), zero);
    CALL(void, n, "setPosition:", P2)(n, sel("setPosition:"), pos);
    CALL(void, n, "setPosVar:", P2)(n, sel("setPosVar:"), var);
    CALL(void, n, "setStartSize:", float)(n, sel("setStartSize:"), fx == 1 ? 9 : fx == 2 ? 14 : 20);
    if (fx == 1) {
        struct { float r, g, b, a; } o = {1, .45f, .1f, .9f};
        CALL(void, n, "setStartColor:", typeof(o))(n, sel("setStartColor:"), o);
        CALL(void, n, "setAngle:", float)(n, sel("setAngle:"), 90);
        CALL(void, n, "setSpeed:", float)(n, sel("setSpeed:"), 32);
    }
    LOG("background %s", f);
}

/** Fills the bottom screen; when animated the artwork pans slowly with sparkles, embers or snow. */
static void moveBack(int w, int h) {
    static struct timespec last;
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    float dt = (t.tv_sec - last.tv_sec) + (t.tv_nsec - last.tv_nsec) / 1e9f;
    last = t;
    if (dt < 0 || dt > .1f) dt = .1f;
    if (live) backTime += dt;
    P2 s = CALL(P2, menuBack, "contentSize")(menuBack, sel("contentSize"));
    float vw = st.winH * w / h, kx = vw / s.x, ky = st.winH / s.y, k = (kx > ky ? kx : ky) * (live ? 1.06f + .03f * sinf(backTime * .23f) : 1);
    backPan = live ? sinf(backTime * .12f) : 0;
    P2 m = {st.winW / 2 + backPan * (s.x * k - vw) / 2, st.winH - s.y * k / 2};
    CALL(void, menuBack, "setScale:", float)(menuBack, sel("setScale:"), k);
    CALL(void, menuBack, "setPosition:", P2)(menuBack, sel("setPosition:"), m);
    if (live && menuFx) CALL(void, menuFx, "update:", float)(menuFx, sel("update:"), dt);
}

static void second(id grid, id arsenal, id back) {
    EGLDisplay d = eglGetCurrentDisplay(); EGLContext c = eglGetCurrentContext();
    EGLSurface dr = eglGetCurrentSurface(EGL_DRAW), rd = eglGetCurrentSurface(EGL_READ);
    if (c == EGL_NO_CONTEXT) return;
    if (bound != window) {
        EGLint id_, n, fmt; EGLConfig cfg;
        eglQueryContext(d, c, EGL_CONFIG_ID, &id_);
        EGLint want[] = {EGL_CONFIG_ID, id_, EGL_NONE};
        if (!eglChooseConfig(d, want, &cfg, 1, &n) || n < 1) return;
        eglGetConfigAttrib(d, cfg, EGL_NATIVE_VISUAL_ID, &fmt);
        ANativeWindow_setBuffersGeometry(window, 0, 0, fmt);
        surface = eglCreateWindowSurface(d, cfg, window, 0);
        bound = window;
        LOG("bottom surface %p err %x", surface, eglGetError());
    }
    if (surface == EGL_NO_SURFACE) return;
    GLint vp[4], sc[4], fb; GLfloat cc[4]; GLboolean st_ = glIsEnabled(GL_SCISSOR_TEST);
    glGetIntegerv(GL_VIEWPORT, vp); glGetIntegerv(GL_SCISSOR_BOX, sc);
    glGetIntegerv(GL_FRAMEBUFFER_BINDING, &fb); glGetFloatv(GL_COLOR_CLEAR_VALUE, cc);
    if (!eglMakeCurrent(d, surface, surface, c)) return;
    eglSwapInterval(d, 0);
    int w = ANativeWindow_getWidth(window), h = ANativeWindow_getHeight(window);
    place(w, h, grid != 0);
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    glDisable(GL_SCISSOR_TEST);
    glClearColor(.03f, .06f, .12f, 1);
    glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT | GL_STENCIL_BUFFER_BIT);
    glEnable(GL_SCISSOR_TEST);
    if (back) {
        float k = w / st.winW > h / st.winH ? w / st.winW : h / st.winH;
        Region r = {0, 0, w, h, (st.winW - w / k) / 2, 0, k};
        if (back == menuBack) moveBack(w, h);
        node(back, &r, h);
        if (back == menuBack && live && menuFx) node(menuFx, &r, h);
    }
    if (grid) node(grid, &st.g, h);
    if (arsenal && st.nAbil > 0) node(arsenal, &st.a, h);
    eglSwapBuffers(d, surface);
    eglMakeCurrent(d, dr, rd, c);
    glBindFramebuffer(GL_FRAMEBUFFER, fb);
    glViewport(vp[0], vp[1], vp[2], vp[3]); glScissor(sc[0], sc[1], sc[2], sc[3]);
    glClearColor(cc[0], cc[1], cc[2], cc[3]);
    if (!st_) glDisable(GL_SCISSOR_TEST);
}

static void draw(id self, id cmd) {
    id grid = 0, arsenal = 0, back = 0;
    pthread_mutex_lock(&lock);
    if (window) scrollCards(self);
    int on = window && find(self, &grid, &arsenal, &back);
    pthread_mutex_unlock(&lock);
    if (on) hideGrid = grid;
    if (window && st.nAbil > 0) hideArsenal = arsenal; // slugs live only on the bottom screen, during dialogues too
    orig(self, cmd);
    hideGrid = hideArsenal = 0;
    pthread_mutex_lock(&lock);
    // the scene may have changed during orig: search again
    if (window) {
        if (tick++ % 4 == 0) buttons(self);
        int fight = find(self, &grid, &arsenal, &back);
        if (!fight) {
            loadBack();
            grid = 0;
            if (!back) back = menuBack; // battle dialogues keep the level background
        }
        second(grid, arsenal, back);
    }
    pthread_mutex_unlock(&lock);
}

JNIEXPORT void JNICALL Java_com_apportable_activity_Pad_setSurface(JNIEnv *env, jclass c, jobject s) {
    pthread_mutex_lock(&lock);
    if (surface != EGL_NO_SURFACE) eglDestroySurface(eglGetDisplay(EGL_DEFAULT_DISPLAY), surface);
    surface = EGL_NO_SURFACE; bound = 0;
    if (window) ANativeWindow_release(window);
    window = s ? ANativeWindow_fromSurface(env, s) : 0;
    st.battle = 0;
    pthread_mutex_unlock(&lock);
}

// ---- achievements, shop and coins ----

static void event(const char *e) {
    pthread_mutex_lock(&lock);
    if (strlen(events) + strlen(e) + 2 < sizeof events) { strcat(events, e); strcat(events, ";"); }
    pthread_mutex_unlock(&lock);
}
static signed char earn(id self, id cmd, id name, float pct) {
    const char *s = name ? CALL(const char *, name, "UTF8String")(name, sel("UTF8String")) : 0;
    char k[128], e[128];
    if (!s || pct < 100 || strlen(s) > 100) return 0;
    snprintf(k, sizeof k, ";%s;", s);
    pthread_mutex_lock(&lock);
    int seen = strstr(earned, k) != 0;
    if (!seen && strlen(earned) + strlen(k) < sizeof earned) strcat(earned, k + 1);
    pthread_mutex_unlock(&lock);
    if (seen) return 0;
    snprintf(e, sizeof e, "+%s", s);
    event(e);
    return 1; // the game adds the coin reward
}
static void onTrophies(id self, id cmd) { event("achievements"); }
static void onSettings(id self, id cmd) { event("settings"); }
static void onStore(id self, id cmd) { event("shop"); }
static int (*coinsOrig)(id, id);
static int coins(id self, id cmd) {
    // an early build of the mod credited 5242880 coins per reward: remove them from the save
    int c = coinsOrig(self, cmd);
    if (c < 0x500000) return c;
    c %= 0x500000;
    CALL(void, self, "setCoins:", int)(self, sel("setCoins:"), c);
    LOG("coins fixed: %d", c);
    return c;
}
static void *replace(const char *cls, const char *name, void *f) {
    id c = getClass(cls), m = c ? getMethod(c, sel(name)) : 0;
    if (!m) { LOG("missing %s %s", cls, name); return 0; }
    return setImp(m, (id) f);
}

JNIEXPORT void JNICALL Java_com_apportable_activity_Pad_config(JNIEnv *env, jclass c, jint back, jboolean anim, jstring ids) {
    const char *s = (*env)->GetStringUTFChars(env, ids, 0);
    pthread_mutex_lock(&lock);
    backWant = back >= 0 && back < (int) (sizeof BACKS / sizeof *BACKS) ? back : 0;
    live = anim;
    strlcpy(earned, s, sizeof earned);
    pthread_mutex_unlock(&lock);
    (*env)->ReleaseStringUTFChars(env, ids, s);
}

JNIEXPORT jstring JNICALL Java_com_apportable_activity_Pad_events(JNIEnv *env, jclass c) {
    char b[sizeof events];
    pthread_mutex_lock(&lock);
    strcpy(b, events); events[0] = 0;
    pthread_mutex_unlock(&lock);
    return b[0] ? (*env)->NewStringUTF(env, b) : 0;
}

JNIEXPORT void JNICALL Java_com_apportable_activity_Pad_card(JNIEnv *env, jclass c, jint dir) {
    pthread_mutex_lock(&lock);
    cardStep += dir;
    pthread_mutex_unlock(&lock);
}

JNIEXPORT void JNICALL Java_com_apportable_activity_Pad_buttons(JNIEnv *env, jclass c, jfloatArray out) {
    pthread_mutex_lock(&lock);
    (*env)->SetFloatArrayRegion(env, out, 0, sizeof menu / sizeof(float), (float *) &menu);
    pthread_mutex_unlock(&lock);
}

JNIEXPORT void JNICALL Java_com_apportable_activity_Pad_state(JNIEnv *env, jclass c, jfloatArray out) {
    pthread_mutex_lock(&lock);
    (*env)->SetFloatArrayRegion(env, out, 0, sizeof st / sizeof(float), (float *) &st);
    pthread_mutex_unlock(&lock);
}

JNIEXPORT jboolean JNICALL Java_com_apportable_activity_Pad_hook(JNIEnv *env, jclass c, jstring dir) {
    char path[512]; const char *d = (*env)->GetStringUTFChars(env, dir, 0);
    strlcpy(path, d, sizeof path); strlcat(path, "/libSystem.so", sizeof path);
    (*env)->ReleaseStringUTFChars(env, dir, d);
    void *h = dlopen(path, RTLD_NOW | RTLD_NOLOAD);
    if (!h) { LOG("libSystem: %s", dlerror()); return JNI_FALSE; }
    struct { void *p; const char *n; } f[] = {{&getClass, "objc_getClass"}, {&sel, "sel_registerName"}, {&objClass, "object_getClass"},
        {&getMethod, "class_getInstanceMethod"}, {&getImp, "class_getMethodImplementation"}, {&setImp, "method_setImplementation"},
        {&className, "object_getClassName"}, {&addMethod, "class_addMethod"},
        {&getIvar, "class_getInstanceVariable"}, {&ivarOffset, "ivar_getOffset"}};
    for (unsigned i = 0; i < sizeof f / sizeof *f; i++)
        if (!(*(void **) f[i].p = dlsym(h, f[i].n))) { LOG("missing %s", f[i].n); return JNI_FALSE; }
    id dc = getClass("CCDirector");
    if (!dc) return JNI_FALSE;
    id director = CALL(id, dc, "sharedDirector")(dc, sel("sharedDirector"));
    id m = getMethod(objClass(director), sel("drawScene"));
    if (!m) { LOG("drawScene not found"); return JNI_FALSE; }
    strlcpy(strrchr(path, '/'), "/libApplication.so", 64);
    void *app = dlopen(path, RTLD_NOW | RTLD_NOLOAD);
    push = app ? (void (*)(void)) dlsym(app, "kmGLPushMatrix") : 0;
    pop = app ? (void (*)(void)) dlsym(app, "kmGLPopMatrix") : 0;
    id gc = getClass("GameGrid"), ac = getClass("AbilityArsenal");
    if (!push || !pop || !gc || !ac) { LOG("missing symbols %p %p %p %p", push, pop, gc, ac); return JNI_FALSE; }
    gridVisit = (void (*)(id, id)) getImp(gc, sel("visit"));
    arsenalVisit = (void (*)(id, id)) getImp(ac, sel("visit"));
    if (!addMethod(gc, sel("visit"), (id) visitGrid, "v8@0:4") || !addMethod(ac, sel("visit"), (id) visitArsenal, "v8@0:4")) { LOG("visit already overridden"); return JNI_FALSE; }
    orig = (void (*)(id, id)) getImp(objClass(director), sel("drawScene"));
    setImp(m, (id) draw);
    replace("GameCenterManager", "earnAchievementWithIdentifier:percentComplete:", earn);
    replace("GameCenterManager", "showAchievements", onTrophies);
    replace("GameCenterManager", "nagGameCenterLogin", onStore);
    replace("GameCenterManager", "GogglePlayLoginAndDisplayStore", onStore);
    replace("TitleLayer", "pressedStore", onSettings);
    id profile = getClass("ProfileSave_37");
    if (profile && *(unsigned *) getImp(profile, sel("coins")) == 0xe59f1010) coinsOrig = replace("ProfileSave_37", "coins", coins); // normal version only
    LOG("hooked %s", className(director));
    return JNI_TRUE;
}
