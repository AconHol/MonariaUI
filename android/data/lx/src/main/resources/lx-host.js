// Host API for user-provided LX sources, as LX on a phone gives it (env 'mobile'), with what its desktop adds to it.
((host, scriptInfo) => {
  const { utility, bytes } = host
  const events = { request: 'request', inited: 'inited', updateAlert: 'updateAlert' }
  let handler, started = false, alerted = false
  // On the desktop these are Buffers, and scripts ask them for text.
  class Bytes extends Uint8Array {
    toString(encoding) { return utility('text', bytes(this), encoding || 'utf8') }
  }
  const from = (value, encoding = 'utf8') =>
    new Bytes(typeof value === 'string' ? utility('from', value, encoding) : value)
  const crypto = {
    aesEncrypt(value, mode, key, iv) { return new Bytes(utility('aes', bytes(value), mode, bytes(key), bytes(iv))) },
    rsaEncrypt(value, key) { return new Bytes(utility('rsa', bytes(value), key)) },
    randomBytes(size) { return new Bytes(utility('random', size)) },
    md5(value) { return utility('md5', bytes(value)) }
  }
  const buffer = {
    from(value, encoding) { return from(value, encoding) },
    bufToString(value, format) { return utility('text', bytes(value), format || 'utf8') }
  }
  const zlib = {
    async inflate(value) { return new Bytes(utility('inflate', bytes(value))) },
    async deflate(value) { return new Bytes(utility('deflate', bytes(value))) }
  }
  const api = {
    EVENT_NAMES: events, version: '2.0.0', env: 'mobile', currentScriptInfo: scriptInfo,
    utils: { crypto: host.native(crypto), buffer: host.native(buffer), zlib: host.native(zlib) },
    request(url, options, callback) {
      if (typeof options === 'function') { callback = options; options = {} }
      const { method, timeout, headers, body, form, formData, binary } = options || {}
      return host.http(url, { method, timeout, headers, body, form, formData, binary: binary === true }, (error, response) => {
        if (error) return callback(error, null, null)
        if (typeof response.body === 'string') try { response.body = JSON.parse(response.body) } catch (_) {}
        else response.body = new Bytes(response.body)
        callback(null, response, response.body)
      })
    },
    async send(event, value) {
      if (event === events.inited) {
        if (started) throw Error('Script is inited')
        started = true
        if (value && value.sources) host.ready({ sources: value.sources })
        else host.reject(Error(value && value.message || 'Missing required parameter init info'))
      } else if (event === events.updateAlert) {
        if (alerted) throw Error('The update alert can only be called once.')
        if (!value || typeof value.log !== 'string') throw Error('log is required.')
        alerted = true
        host.update(JSON.stringify({ log: value.log, updateUrl: value.updateUrl }))
      } else throw Error('The event is not supported: ' + event)
    },
    async on(event, callback) {
      if (event !== events.request) throw Error('The event is not supported: ' + event)
      handler = callback
    }
  }
  host.native(api)
  for (const part of [events, api.utils, ...Object.values(api.utils), scriptInfo, api]) Object.freeze(part)
  globalThis.lx = api
  host.serve(data => {
    if (typeof handler !== 'function') throw Error('Request event is not defined')
    return handler.call(api, data)
  })
})({ ...__host, update: __update }, __scriptInfo)
delete globalThis.__host
delete globalThis.__update
delete globalThis.__scriptInfo
