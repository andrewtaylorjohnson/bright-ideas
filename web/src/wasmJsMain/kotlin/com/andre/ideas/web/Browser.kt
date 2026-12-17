@file:OptIn(ExperimentalWasmJsInterop::class)

package com.andre.ideas.web

import kotlinx.coroutines.await
import kotlin.js.Promise

/*
 * The browser features the website uses, as small JavaScript snippets. Bytes cross between
 * Kotlin and JavaScript as "binary strings" (one character per byte), which both sides convert
 * quickly.
 */

// ---- bytes ----

fun ByteArray.toBinaryString(): String = CharArray(size) { (this[it].toInt() and 255).toChar() }.concatToString()

fun String.binaryToBytes(): ByteArray = ByteArray(length) { this[it].code.toByte() }

// ---- IndexedDB: two stores, "kv" (text) and "media" (bytes) ----

@JsFun(
    """(name) => new Promise((res, rej) => {
        const r = indexedDB.open(name, 1);
        r.onupgradeneeded = () => { r.result.createObjectStore('kv'); r.result.createObjectStore('media'); };
        r.onsuccess = () => res(r.result);
        r.onerror = () => rej(r.error);
    })""",
)
private external fun idbOpen(name: String): Promise<JsAny>

@JsFun(
    """(db, store, key) => new Promise((res, rej) => {
        const r = db.transaction(store).objectStore(store).get(key);
        r.onsuccess = () => {
            const v = r.result;
            if (v === undefined || v === null) res(null);
            else if (typeof v === 'string') res(v);
            else { let s = ''; const C = 0x8000; for (let i = 0; i < v.length; i += C) s += String.fromCharCode.apply(null, v.subarray(i, i + C)); res(s); }
        };
        r.onerror = () => rej(r.error);
    })""",
)
private external fun idbGet(db: JsAny, store: String, key: String): Promise<JsString?>

@JsFun(
    """(db, store, key, value, binary) => new Promise((res, rej) => {
        let v = value;
        if (binary) { v = new Uint8Array(value.length); for (let i = 0; i < value.length; i++) v[i] = value.charCodeAt(i); }
        const t = db.transaction(store, 'readwrite');
        t.objectStore(store).put(v, key);
        t.oncomplete = () => res(null);
        t.onerror = () => rej(t.error);
    })""",
)
private external fun idbPut(db: JsAny, store: String, key: String, value: String, binary: Boolean): Promise<JsAny?>

@JsFun(
    """(db, store, key) => new Promise((res, rej) => {
        const t = db.transaction(store, 'readwrite');
        t.objectStore(store).delete(key);
        t.oncomplete = () => res(null);
        t.onerror = () => rej(t.error);
    })""",
)
private external fun idbDelete(db: JsAny, store: String, key: String): Promise<JsAny?>

/** Every key starting with [prefix], joined by newlines. */
@JsFun(
    """(db, store, prefix) => new Promise((res, rej) => {
        const range = prefix ? IDBKeyRange.bound(prefix, prefix + '￿') : undefined;
        const r = db.transaction(store).objectStore(store).getAllKeys(range);
        r.onsuccess = () => res(r.result.join('\n'));
        r.onerror = () => rej(r.error);
    })""",
)
private external fun idbKeys(db: JsAny, store: String, prefix: String): Promise<JsString>

@JsFun("(name) => new Promise((res) => { const r = indexedDB.deleteDatabase(name); r.onsuccess = () => res(null); r.onerror = () => res(null); r.onblocked = () => res(null); })")
private external fun idbDrop(name: String): Promise<JsAny?>

/** The browser's own database, for canvases kept on this computer. */
class Idb private constructor(private val db: JsAny) {
    suspend fun getText(key: String): String? = idbGet(db, "kv", key).await<JsString?>()?.toString()
    suspend fun putText(key: String, value: String) { idbPut(db, "kv", key, value, false).await<JsAny?>() }
    suspend fun deleteText(key: String) { idbDelete(db, "kv", key).await<JsAny?>() }
    suspend fun textKeys(prefix: String): List<String> = keys("kv", prefix)

    suspend fun getBytes(key: String): ByteArray? = idbGet(db, "media", key).await<JsString?>()?.toString()?.binaryToBytes()
    suspend fun putBytes(key: String, bytes: ByteArray) { idbPut(db, "media", key, bytes.toBinaryString(), true).await<JsAny?>() }
    suspend fun deleteBytes(key: String) { idbDelete(db, "media", key).await<JsAny?>() }
    suspend fun byteKeys(prefix: String): List<String> = keys("media", prefix)

    private suspend fun keys(store: String, prefix: String): List<String> =
        idbKeys(db, store, prefix).await<JsString>().toString().split('\n').filter { it.isNotEmpty() }

    companion object {
        const val NAME = "bright-ideas"
        suspend fun open(): Idb = Idb(idbOpen(NAME).await<JsAny>())
        /** Deletes everything this site kept in the browser's database. */
        suspend fun drop() { idbDrop(NAME).await<JsAny?>() }
    }
}

// ---- small settings: localStorage (kept) and sessionStorage (until the tab closes) ----

@JsFun("(session, key) => { const s = session ? sessionStorage : localStorage; return s.getItem(key); }")
external fun storageGet(session: Boolean, key: String): String?

@JsFun("(session, key, value) => { const s = session ? sessionStorage : localStorage; if (value === null) s.removeItem(key); else s.setItem(key, value); }")
external fun storageSet(session: Boolean, key: String, value: String?)

// ---- pictures: the browser's file chooser, and pasting ----

@JsFun(
    """(onBytes) => {
        const i = document.createElement('input');
        i.type = 'file'; i.accept = 'image/*';
        i.onchange = () => {
            const f = i.files && i.files[0];
            if (!f) return;
            f.arrayBuffer().then(b => { const a = new Uint8Array(b); let s = ''; const C = 0x8000; for (let k = 0; k < a.length; k += C) s += String.fromCharCode.apply(null, a.subarray(k, k + C)); onBytes(s); });
        };
        i.click();
    }""",
)
external fun pickImageFile(onBytes: (String) -> Unit)

/**
 * Listens for pastes: [onImage] gets a pasted picture's bytes, [onOther] is called when there's
 * no picture (so the canvas pastes what was copied in it). Both only when [active] says so.
 */
@JsFun(
    """(active, onImage, onOther) => {
        document.addEventListener('paste', (e) => {
            if (!active()) return;
            const items = (e.clipboardData && e.clipboardData.items) || [];
            for (const it of items) {
                if (it.kind === 'file' && it.type.startsWith('image/')) {
                    const f = it.getAsFile();
                    e.preventDefault();
                    f.arrayBuffer().then(b => { const a = new Uint8Array(b); let s = ''; const C = 0x8000; for (let k = 0; k < a.length; k += C) s += String.fromCharCode.apply(null, a.subarray(k, k + C)); onImage(s); });
                    return;
                }
            }
            e.preventDefault();
            onOther();
        });
    }""",
)
external fun listenForPaste(active: () -> Boolean, onImage: (String) -> Unit, onOther: () -> Unit)

@JsFun("(text) => { try { navigator.clipboard.writeText(text); } catch (e) {} }")
external fun copyTextToClipboard(text: String)

/** The page's own right-click menu would cover ours: turned off over the app. */
@JsFun("() => document.addEventListener('contextmenu', (e) => e.preventDefault())")
external fun disableContextMenu()

// ---- dates ----

@JsFun(
    """(ms) => {
        const d = new Date(ms), now = new Date();
        const o = { month: 'short', day: 'numeric', hour: 'numeric', minute: '2-digit' };
        if (d.getFullYear() !== now.getFullYear()) o.year = 'numeric';
        return d.toLocaleString(undefined, o);
    }""",
)
external fun formatDateJs(ms: Double): String

fun formatDate(millis: Long): String = formatDateJs(millis.toDouble())

/** Where this page was loaded from ("https://..."), which is also the sync server. */
@JsFun("() => window.location.origin")
external fun pageOrigin(): String

/** Lets the page work offline once loaded (see service-worker.js), where the browser allows it. */
@JsFun("() => { if ('serviceWorker' in navigator && location.protocol === 'https:') navigator.serviceWorker.register('service-worker.js').catch(() => {}); }")
external fun registerServiceWorker()

/** Fetches a file that came with the page, as bytes. */
@JsFun(
    """(url) => fetch(url).then(r => { if (!r.ok) throw new Error(r.status); return r.arrayBuffer(); })
        .then(b => { const a = new Uint8Array(b); let s = ''; const C = 0x8000; for (let k = 0; k < a.length; k += C) s += String.fromCharCode.apply(null, a.subarray(k, k + C)); return s; })""",
)
private external fun fetchBinary(url: String): Promise<JsString>

suspend fun fetchBytes(url: String): ByteArray = fetchBinary(url).await<JsString>().toString().binaryToBytes()

/** Takes away the "Bright Ideas" shown while the page loads. */
@JsFun("() => { const e = document.getElementById('loading'); if (e) e.remove(); }")
external fun hideLoading()
