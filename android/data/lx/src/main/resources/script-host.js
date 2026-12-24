// What a script finds in its realm beyond the language: console, timers, encoders, addresses. No platform credentials
// or Java objects enter it. The event loop is in Kotlin: the natives return at once, and what they started comes back
// through __ink, one turn each.
globalThis.__host = (({ write, timer, send, abort, take, done, utility }) => {
  const timers = new Map(), requests = new Map(), natives = new WeakSet()
  let last = 0
  const native = target => {
    for (const value of Object.values(target)) if (typeof value === 'function') natives.add(value)
    return target
  }
  const source = Function.prototype.toString
  Object.defineProperty(Function.prototype, 'toString', { writable: true, configurable: true, value: function toString() {
    return natives.has(this) ? `function ${this.name}() { [native code] }` : source.call(this)
  } })
  natives.add(Function.prototype.toString)

  const bytes = value => new Int8Array(typeof value === 'string' ? utility('from', value, 'utf8')
    : ArrayBuffer.isView(value) ? value.buffer.slice(value.byteOffset, value.byteOffset + value.byteLength) : value || 0)
  // An error in one line, with where it came from for the log.
  const describe = (error, trace) => {
    if (error === undefined || error === null) return String(error)
    if (typeof error !== 'object') return String(error)
    const message = error.message === undefined ? show(error) : `${error.name || 'Error'}: ${error.message}`
    return trace && error.stack ? message + '\n' + String(error.stack).trimEnd().split('\n').slice(0, 4).join('\n') : message
  }
  const show = value => {
    if (typeof value === 'string') return value
    if (value instanceof Error) return describe(value, true)
    if (typeof value === 'object' && value) try {
      const text = JSON.stringify(value)
      if (text !== undefined) return text
    } catch (_) {}
    try { return String(value) } catch (_) { return Object.prototype.toString.call(value) }
  }
  const line = level => (...args) => { write(level, args.map(show).join(' ')) }
  const quiet = () => {}
  globalThis.console = native({
    log: line('log'), debug: line('debug'), info: line('info'), warn: line('warn'), error: line('error'),
    trace: line('debug'), dir: line('log'), table: line('log'), group: line('log'), groupCollapsed: line('log'),
    groupEnd: quiet, time: quiet, timeLog: quiet, timeEnd: quiet, count: quiet, clear: quiet,
    assert(value, ...args) { if (!value) write('error', ['Assertion failed', ...args].map(show).join(' ')) }
  })

  const start = (callback, ms, args, repeat) => {
    if (typeof callback !== 'function') throw TypeError('callback required a function')
    const id = ++last, wait = Math.min(Math.max(Math.trunc(Number(ms)) || 0, repeat ? 10 : 0), 0x7fffffff)
    timers.set(id, { callback, args, wait, repeat })
    timer(id, wait)
    return id
  }
  const stop = id => { if (timers.delete(id)) timer(id, -1) }
  Object.assign(globalThis, native({
    setTimeout(callback, ms, ...args) { return start(callback, ms, args, false) },
    setInterval(callback, ms, ...args) { return start(callback, ms, args, true) },
    setImmediate(callback, ...args) { return start(callback, 0, args, false) },
    clearTimeout(id) { stop(id) },
    clearInterval(id) { stop(id) },
    clearImmediate(id) { stop(id) },
    queueMicrotask(callback) { Promise.resolve().then(callback) },
    atob(value) { return utility('text', utility('from', String(value), 'base64'), 'latin1') },
    btoa(value) {
      value = String(value)
      if (/[^\0-\xff]/.test(value)) throw Error('The string contains characters outside of the Latin1 range')
      return utility('text', utility('from', value, 'latin1'), 'base64')
    }
  }))
  globalThis.TextEncoder = class TextEncoder {
    get encoding() { return 'utf-8' }
    encode(value = '') { return new Uint8Array(utility('from', String(value), 'utf8')) }
  }
  globalThis.TextDecoder = class TextDecoder {
    constructor(encoding = 'utf-8') { this.encoding = String(encoding).toLowerCase() }
    decode(value) { return value === undefined ? '' : utility('text', bytes(value), this.encoding) }
  }

  const encode = value => encodeURIComponent(value).replace(/%20/g, '+')
    .replace(/[!'()~]/g, c => '%' + c.charCodeAt(0).toString(16).toUpperCase())
  const decode = value => {
    value = value.replace(/\+/g, ' ')
    try { return decodeURIComponent(value) } catch (_) { return value }
  }
  class URLSearchParams {
    #rows = []
    #changed
    constructor(init = '', changed) {
      this.#changed = changed || quiet
      if (typeof init === 'object' && init !== null) {
        for (const [key, value] of init[Symbol.iterator] ? init : Object.entries(init)) this.#rows.push([String(key), String(value)])
      } else for (const part of String(init).replace(/^\?/, '').split('&')) if (part) {
        const at = part.indexOf('=')
        this.#rows.push(at < 0 ? [decode(part), ''] : [decode(part.slice(0, at)), decode(part.slice(at + 1))])
      }
    }
    get size() { return this.#rows.length }
    append(key, value) { this.#rows.push([String(key), String(value)]); this.#changed(this) }
    delete(key) { this.#rows = this.#rows.filter(row => row[0] !== String(key)); this.#changed(this) }
    get(key) { return this.#rows.find(row => row[0] === String(key))?.[1] ?? null }
    getAll(key) { return this.#rows.filter(row => row[0] === String(key)).map(row => row[1]) }
    has(key) { return this.#rows.some(row => row[0] === String(key)) }
    set(key, value) {
      const at = this.#rows.findIndex(row => row[0] === String(key))
      if (at < 0) return this.append(key, value)
      this.#rows = this.#rows.filter((row, i) => i <= at || row[0] !== String(key))
      this.#rows[at] = [String(key), String(value)]
      this.#changed(this)
    }
    sort() { this.#rows.sort((a, b) => a[0] < b[0] ? -1 : a[0] > b[0] ? 1 : 0); this.#changed(this) }
    forEach(callback, self) { for (const [key, value] of this.#rows) callback.call(self, value, key, this) }
    keys() { return this.#rows.map(row => row[0])[Symbol.iterator]() }
    values() { return this.#rows.map(row => row[1])[Symbol.iterator]() }
    entries() { return this.#rows.map(row => [...row])[Symbol.iterator]() }
    [Symbol.iterator]() { return this.entries() }
    toString() { return this.#rows.map(row => encode(row[0]) + '=' + encode(row[1])).join('&') }
  }
  class URL {
    #parts
    #params
    constructor(value, base) { this.#read(String(value), base === undefined ? '' : String(base)) }
    #read(value, base) {
      const raw = utility('url', value, base)
      if (!raw) throw TypeError('Invalid URL: ' + value)
      this.#parts = JSON.parse(raw)
      this.#params = undefined
    }
    #with(change) { this.#read(this.#text({ ...this.#parts, ...change }), '') }
    #text(p) {
      const user = p.username ? p.username + (p.password ? ':' + p.password : '') + '@' : ''
      return p.protocol + '//' + user + p.hostname + (p.port ? ':' + p.port : '') + p.pathname + p.search + p.hash
    }
    static canParse(value, base) { try { return !!new URL(value, base) } catch (_) { return false } }
    get href() { return this.#text(this.#parts) }
    set href(value) { this.#read(String(value), '') }
    get origin() { return this.protocol + '//' + this.host }
    get protocol() { return this.#parts.protocol }
    set protocol(value) { this.#with({ protocol: String(value).replace(/:*$/, ':'), port: '' }) }
    get username() { return this.#parts.username }
    get password() { return this.#parts.password }
    get hostname() { return this.#parts.hostname }
    set hostname(value) { this.#with({ hostname: String(value) }) }
    get port() { return this.#parts.port }
    set port(value) { this.#with({ port: String(value) }) }
    get host() { return this.hostname + (this.port ? ':' + this.port : '') }
    set host(value) { const [hostname, port = ''] = String(value).split(':'); this.#with({ hostname, port }) }
    get pathname() { return this.#parts.pathname }
    set pathname(value) { this.#with({ pathname: String(value).replace(/^\/?/, '/') }) }
    get search() { return this.#parts.search }
    set search(value) { this.#with({ search: value === '' ? '' : String(value).replace(/^\??/, '?') }) }
    get hash() { return this.#parts.hash }
    set hash(value) { this.#with({ hash: value === '' ? '' : String(value).replace(/^#?/, '#') }) }
    get searchParams() {
      return this.#params ||= new URLSearchParams(this.search, params => {
        const text = params.toString()
        this.#parts.search = text && '?' + text
      })
    }
    toString() { return this.href }
    toJSON() { return this.href }
  }
  Object.assign(globalThis, { URL, URLSearchParams })

  let serve = () => { throw Error('Request event is not defined') }
  const turns = {
    tick(id) {
      const entry = timers.get(id)
      if (!entry) return
      if (entry.repeat) timer(id, entry.wait); else timers.delete(id)
      entry.callback.apply(undefined, entry.args)
    },
    reply(id) {
      const callback = requests.get(id)
      requests.delete(id)
      const response = JSON.parse(take(id))
      if (response.error) return callback(Error(response.error))
      const body = take(-id)
      response.body = typeof body === 'string' ? body : new Uint8Array(body)
      callback(null, response)
    },
    call(id) {
      new Promise(resolve => resolve(serve(JSON.parse(take(id))))).then(value => {
        done(id, true, JSON.stringify(value === undefined ? null : value))
      }).catch(error => {
        if (error instanceof Error) write('error', describe(error, true))
        done(id, false, describe(error))
      })
    }
  }
  Object.defineProperty(globalThis, '__ink', { value: (kind, id) => { turns[kind](id) } })

  return {
    native, bytes, utility, describe,
    serve(callback) { serve = callback },
    ready(value) { done(0, true, JSON.stringify(value)) },
    reject(error) { done(0, false, describe(error)) },
    // [callback] gets an error, or the response with its body as text (as bytes if asked).
    http(url, options, callback) {
      const id = ++last, body = options.body
      if (body instanceof ArrayBuffer || ArrayBuffer.isView(body))
        options = { ...options, body: undefined, bytes: utility('text', bytes(body), 'base64') }
      requests.set(id, callback)
      send(id, String(url), JSON.stringify(options))
      return () => {
        if (!requests.has(id)) return
        requests.delete(id)
        abort(id)
        Promise.resolve().then(() => callback(Error('aborted')))
      }
    }
  }
})({ write: __write, timer: __timer, send: __send, abort: __abort, take: __take, done: __done, utility: __utility })
for (const name of ['__write', '__timer', '__send', '__abort', '__take', '__done', '__utility']) delete globalThis[name]
