// The names a MusicFree plugin finds besides the language and script-host.js: requests the browser's way, forms, blobs,
// events. What they are made of is https://musicfree.catcat.work/plugin/runtime.html; streams are left out.
globalThis.__web = (host => {
  const { bytes, utility, native } = host
  const join = parts => {
    const all = parts.map(part => new Uint8Array(bytes(part).buffer))
    const out = new Uint8Array(all.reduce((n, part) => n + part.length, 0))
    let at = 0
    for (const part of all) { out.set(part, at); at += part.length }
    return out
  }
  const text = value => utility('text', bytes(value), 'utf8')

  class DOMException extends Error {
    constructor(message = '', name = 'Error') { super(message); Object.defineProperty(this, 'name', { value: name }) }
  }
  class Event {
    constructor(type, init = {}) { Object.assign(this, { type: String(type), bubbles: !!init.bubbles, cancelable: !!init.cancelable, defaultPrevented: false }) }
    preventDefault() { if (this.cancelable) this.defaultPrevented = true }
    stopPropagation() {}
    stopImmediatePropagation() {}
  }
  class CustomEvent extends Event {
    constructor(type, init = {}) { super(type, init); this.detail = init.detail ?? null }
  }
  class EventTarget {
    #all = new Map()
    addEventListener(type, callback, options) {
      if (!callback) return
      const rows = this.#all.get(type) || []
      if (!rows.some(row => row.callback === callback)) rows.push({ callback, once: !!options?.once })
      this.#all.set(type, rows)
    }
    removeEventListener(type, callback) { this.#all.set(type, (this.#all.get(type) || []).filter(row => row.callback !== callback)) }
    dispatchEvent(event) {
      Object.assign(event, { target: this, currentTarget: this })
      if (typeof this['on' + event.type] === 'function') this['on' + event.type](event)
      for (const row of [...(this.#all.get(event.type) || [])]) {
        if (row.once) this.removeEventListener(event.type, row.callback)
        typeof row.callback === 'function' ? row.callback.call(this, event) : row.callback.handleEvent(event)
      }
      return !event.defaultPrevented
    }
  }

  const aborted = () => new DOMException('The operation was aborted.', 'AbortError')
  const end = Symbol()
  class AbortSignal extends EventTarget {
    aborted = false
    reason = undefined
    onabort = null
    throwIfAborted() { if (this.aborted) throw this.reason }
    [end](reason) {
      if (this.aborted) return
      this.aborted = true
      this.reason = reason === undefined ? aborted() : reason
      this.dispatchEvent(new Event('abort'))
    }
    static abort(reason) { const signal = new AbortSignal(); signal[end](reason); return signal }
    static timeout(ms) {
      const signal = new AbortSignal()
      setTimeout(() => signal[end](new DOMException('The operation timed out.', 'TimeoutError')), ms)
      return signal
    }
    static any(signals) {
      const signal = new AbortSignal()
      for (const one of signals) {
        if (one.aborted) signal[end](one.reason)
        else one.addEventListener('abort', () => signal[end](one.reason), { once: true })
      }
      return signal
    }
  }
  class AbortController {
    signal = new AbortSignal()
    abort(reason) { this.signal[end](reason) }
  }

  class Blob {
    #data
    constructor(parts = [], { type = '' } = {}) {
      this.#data = join([...parts].map(part => part instanceof Blob ? part.#data
        : typeof part === 'string' || part instanceof ArrayBuffer || ArrayBuffer.isView(part) ? part : String(part)))
      this.type = String(type).toLowerCase()
    }
    get size() { return this.#data.length }
    async arrayBuffer() { return this.#data.slice().buffer }
    async bytes() { return this.#data.slice() }
    async text() { return text(this.#data) }
    slice(from, to, type = '') { return new Blob([this.#data.slice(from, to)], { type }) }
    static of(blob) { return blob.#data }
  }
  const content = Blob.of
  delete Blob.of
  class File extends Blob {
    constructor(parts, name, init = {}) { super(parts, init); this.name = String(name); this.lastModified = init.lastModified ?? Date.now() }
  }
  class FileReader extends EventTarget {
    readyState = 0
    result = null
    error = null
    #read(blob, turn) {
      Promise.resolve().then(() => {
        this.result = turn(content(blob))
        this.readyState = 2
        this.dispatchEvent(new Event('load'))
        this.dispatchEvent(new Event('loadend'))
      })
    }
    readAsText(blob) { this.#read(blob, text) }
    readAsArrayBuffer(blob) { this.#read(blob, data => data.slice().buffer) }
    readAsDataURL(blob) { this.#read(blob, data => `data:${blob.type || 'application/octet-stream'};base64,` + utility('text', bytes(data), 'base64')) }
  }
  class FormData {
    #rows = []
    #value(value, name) {
      if (!(value instanceof Blob)) return String(value)
      return value instanceof File && name === undefined ? value : new File([value], name ?? 'blob', { type: value.type })
    }
    append(key, value, name) { this.#rows.push([String(key), this.#value(value, name)]) }
    set(key, value, name) { this.delete(key); this.append(key, value, name) }
    delete(key) { this.#rows = this.#rows.filter(row => row[0] !== String(key)) }
    get(key) { return this.#rows.find(row => row[0] === String(key))?.[1] ?? null }
    getAll(key) { return this.#rows.filter(row => row[0] === String(key)).map(row => row[1]) }
    has(key) { return this.#rows.some(row => row[0] === String(key)) }
    forEach(callback, self) { for (const [key, value] of this.#rows) callback.call(self, value, key, this) }
    keys() { return this.#rows.map(row => row[0])[Symbol.iterator]() }
    values() { return this.#rows.map(row => row[1])[Symbol.iterator]() }
    entries() { return this.#rows.map(row => [...row])[Symbol.iterator]() }
    [Symbol.iterator]() { return this.entries() }
  }

  /** What to send for [body], and the type it has unless the plugin names one. */
  const pack = body => {
    if (body === undefined || body === null) return {}
    if (typeof body === 'string') return { body, type: 'text/plain;charset=UTF-8' }
    if (body instanceof URLSearchParams) return { body: body.toString(), type: 'application/x-www-form-urlencoded;charset=UTF-8' }
    if (body instanceof Blob) return { body: content(body), type: body.type || undefined }
    if (body instanceof ArrayBuffer || ArrayBuffer.isView(body)) return { body }
    if (!(body instanceof FormData)) return { body: String(body), type: 'text/plain;charset=UTF-8' }
    const edge = 'form' + Math.random().toString(36).slice(2) + Date.now().toString(36)
    const quote = value => value.replace(/\r?\n/g, '%0D%0A').replace(/"/g, '%22')
    const parts = []
    for (const [key, value] of body) {
      parts.push(`--${edge}\r\nContent-Disposition: form-data; name="${quote(key)}"` + (value instanceof File
        ? `; filename="${quote(value.name)}"\r\nContent-Type: ${value.type || 'application/octet-stream'}` : '') + '\r\n\r\n')
      parts.push(value instanceof File ? content(value) : value, '\r\n')
    }
    return { body: join([...parts, `--${edge}--\r\n`]), type: 'multipart/form-data; boundary=' + edge, whole: true }
  }

  class Headers {
    #rows = new Map()
    constructor(init) {
      if (!init) return
      for (const [key, value] of typeof init[Symbol.iterator] === 'function' ? init : Object.entries(init)) this.append(key, value)
    }
    append(key, value) {
      key = String(key).toLowerCase()
      this.#rows.set(key, this.#rows.has(key) ? this.#rows.get(key) + ', ' + value : String(value).trim())
    }
    set(key, value) { this.#rows.set(String(key).toLowerCase(), String(value).trim()) }
    get(key) { return this.#rows.get(String(key).toLowerCase()) ?? null }
    has(key) { return this.#rows.has(String(key).toLowerCase()) }
    delete(key) { this.#rows.delete(String(key).toLowerCase()) }
    forEach(callback, self) { for (const [key, value] of this) callback.call(self, value, key, this) }
    keys() { return [...this].map(row => row[0])[Symbol.iterator]() }
    values() { return [...this].map(row => row[1])[Symbol.iterator]() }
    entries() { return [...this.#rows].sort((a, b) => a[0] < b[0] ? -1 : 1)[Symbol.iterator]() }
    [Symbol.iterator]() { return this.entries() }
  }
  class Body {
    #data
    bodyUsed = false
    body = null
    constructor(data) { this.#data = data }
    #take() {
      if (this.bodyUsed) throw TypeError('Already read')
      this.bodyUsed = true
      return this.#data === undefined ? new Uint8Array() : join([this.#data])
    }
    async arrayBuffer() { return this.#take().buffer }
    async bytes() { return this.#take() }
    async text() { return text(this.#take()) }
    async json() { return JSON.parse(text(this.#take())) }
    async blob() { return new Blob([this.#take()], { type: this.headers.get('content-type') || '' }) }
    static of(one) { return one.#data }
  }
  const held = Body.of
  delete Body.of
  class Request extends Body {
    constructor(input, init = {}) {
      const from = input instanceof Request ? input : undefined
      const packed = init.body === undefined && from ? { body: held(from) } : pack(init.body)
      super(packed.body)
      this.url = from ? from.url : new URL(String(input)).href
      this.method = String(init.method || from?.method || 'GET').toUpperCase()
      this.headers = new Headers(init.headers || from?.headers)
      if (packed.type && (packed.whole || !this.headers.has('content-type'))) this.headers.set('content-type', packed.type)
      this.credentials = init.credentials || from?.credentials || 'same-origin'
      this.signal = init.signal || from?.signal || null
    }
    clone() { return new Request(this) }
  }
  class Response extends Body {
    constructor(body, init = {}) {
      const packed = pack(body)
      super(packed.body)
      this.status = init.status ?? 200
      this.ok = this.status >= 200 && this.status < 300
      this.statusText = init.statusText ?? ''
      this.headers = new Headers(init.headers)
      if (packed.type && !this.headers.has('content-type')) this.headers.set('content-type', packed.type)
      this.url = ''
      this.redirected = false
      this.type = 'default'
    }
    clone() { return Object.assign(new Response(held(this), this), { url: this.url }) }
    static json(value, init) { return new Response(JSON.stringify(value), { ...init, headers: { 'content-type': 'application/json', ...init?.headers } }) }
    static error() { return Object.assign(new Response(null, { status: 200 }), { status: 0, ok: false, type: 'error' }) }
  }
  const jar = { omit: 'none', include: 'both' }
  const fetch = (input, init) => new Promise((resolve, reject) => {
    const request = new Request(input, init), signal = request.signal
    if (signal?.aborted) throw signal.reason
    const cancel = host.http(request.url, {
      method: request.method, headers: Object.fromEntries(request.headers), body: held(request), binary: true, cookies: jar[request.credentials] || 'auto'
    }, (error, raw) => {
      if (error) return reject(signal?.aborted ? signal.reason : Object.assign(TypeError('Network request failed'), { cause: error }))
      resolve(Object.assign(new Response(raw.body, { status: raw.statusCode, statusText: raw.statusMessage, headers: raw.headers }), { url: raw.url }))
    })
    signal?.addEventListener('abort', cancel, { once: true })
  })

  class XMLHttpRequest extends EventTarget {
    static UNSENT = 0
    static OPENED = 1
    static HEADERS_RECEIVED = 2
    static LOADING = 3
    static DONE = 4
    readyState = 0
    status = 0
    statusText = ''
    response = ''
    responseURL = ''
    responseType = ''
    timeout = 0
    withCredentials = false
    upload = new EventTarget()
    #send
    #answer = new Headers()
    #cancel
    get responseText() { return typeof this.response === 'string' ? this.response : '' }
    #state(state) { this.readyState = state; this.dispatchEvent(new Event('readystatechange')) }
    #finish(kind) { this.#state(4); this.dispatchEvent(new Event(kind)); this.dispatchEvent(new Event('loadend')) }
    open(method, url) { this.#send = { method: String(method).toUpperCase(), url: new URL(String(url)).href, headers: new Headers() }; this.#state(1) }
    setRequestHeader(key, value) { this.#send.headers.append(key, value) }
    getResponseHeader(key) { return this.#answer.get(key) }
    getAllResponseHeaders() { return [...this.#answer].map(row => row.join(': ') + '\r\n').join('') }
    overrideMimeType() {}
    send(data) {
      const { method, url, headers } = this.#send, packed = pack(data)
      if (packed.type && (packed.whole || !headers.has('content-type'))) headers.set('content-type', packed.type)
      const start = Date.now(), raw = this.responseType === 'arraybuffer' || this.responseType === 'blob'
      this.#cancel = host.http(url, { method, headers: Object.fromEntries(headers), body: packed.body, timeout: this.timeout, binary: raw, cookies: 'auto', charset: true },
        (error, reply) => {
          this.#cancel = undefined
          if (error) return this.#finish(error.message === 'aborted' ? 'abort' : this.timeout && Date.now() - start >= this.timeout ? 'timeout' : 'error')
          Object.assign(this, { status: reply.statusCode, statusText: reply.statusMessage, responseURL: reply.url })
          this.#answer = new Headers(reply.headers)
          this.response = this.responseType === 'arraybuffer' ? reply.body.buffer
            : this.responseType === 'blob' ? new Blob([reply.body], { type: this.#answer.get('content-type') || '' }) : reply.body
          if (this.responseType === 'json') try { this.response = JSON.parse(reply.body) } catch (_) { this.response = null }
          this.#finish('load')
        })
    }
    abort() { this.#cancel?.() }
  }
  for (const [key, value] of [['UNSENT', 0], ['OPENED', 1], ['HEADERS_RECEIVED', 2], ['LOADING', 3], ['DONE', 4]])
    Object.defineProperty(XMLHttpRequest.prototype, key, { value })

  const clone = (value, seen) => {
    if (typeof value === 'function' || typeof value === 'symbol') throw new DOMException('Could not be cloned.', 'DataCloneError')
    if (typeof value !== 'object' || value === null) return value
    if (seen.has(value)) return seen.get(value)
    const keep = copy => { seen.set(value, copy); return copy }
    if (value instanceof Date) return keep(new Date(value))
    if (value instanceof RegExp) return keep(new RegExp(value.source, value.flags))
    if (value instanceof ArrayBuffer) return keep(value.slice(0))
    if (ArrayBuffer.isView(value)) return keep(value.slice())
    if (value instanceof Map) { const copy = keep(new Map()); for (const [k, v] of value) copy.set(clone(k, seen), clone(v, seen)); return copy }
    if (value instanceof Set) { const copy = keep(new Set()); for (const v of value) copy.add(clone(v, seen)); return copy }
    if (value instanceof Error) return keep(Object.assign(new value.constructor(value.message), { stack: value.stack }))
    const copy = keep(Array.isArray(value) ? [] : {})
    for (const key of Object.keys(value)) copy[key] = clone(value[key], seen)
    return copy
  }
  // libraries tell these apart by their names
  for (const made of [Blob, File, FormData, Headers, Request, Response, AbortSignal, AbortController, XMLHttpRequest, Event, URL, URLSearchParams])
    Object.defineProperty(made.prototype, Symbol.toStringTag, { value: made.name, configurable: true })
  const began = Date.now(), fill = array => {
    new Int8Array(array.buffer, array.byteOffset, array.byteLength).set(utility('random', array.byteLength))
    return array
  }
  const frame = callback => setTimeout(() => callback(Date.now() - began), 16)
  Object.assign(globalThis, {
    DOMException, Event, CustomEvent, EventTarget, AbortSignal, AbortController, Blob, File, FileReader, FormData, Headers, Request, Response,
    XMLHttpRequest, navigator: { product: 'ReactNative', userAgent: 'MusicFree' }, performance: { now: () => Date.now() - began, timeOrigin: began },
    crypto: native({ getRandomValues: fill, randomUUID() {
      const b = fill(new Uint8Array(16)); b[6] = b[6] & 15 | 64; b[8] = b[8] & 63 | 128
      return [...b].map((n, i) => ([4, 6, 8, 10].includes(i) ? '-' : '') + n.toString(16).padStart(2, '0')).join('')
    } }),
    ...native({ fetch, structuredClone: value => clone(value, new Map()),
      requestAnimationFrame: frame, cancelAnimationFrame: id => clearTimeout(id),
      requestIdleCallback: callback => setTimeout(() => callback({ didTimeout: false, timeRemaining: () => 10 }), 1), cancelIdleCallback: id => clearTimeout(id) })
  })
  return { pack, content, Blob, FormData }
})(__host)
