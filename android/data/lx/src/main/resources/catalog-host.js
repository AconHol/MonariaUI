// CommonJS compatibility for the published MusicFree plugin protocol.
((host, libraries) => {
  const modules = Object.create(null)
  function axiosClient(defaults = {}) {
    const hooks = () => {
      const pairs = []
      return {
        use(ok, fail) { return pairs.push([ok, fail]) - 1 },
        eject(id) { pairs[id] = [] },
        run(promise) { return pairs.reduce((p, pair) => p.then(...pair), promise) }
      }
    }
    const interceptors = { request: hooks(), response: hooks() }
    async function dispatch(config) {
      let url = config.url
      if (config.baseURL && !/^https?:\/\//i.test(url))
        url = config.baseURL.replace(/\/$/, '') + '/' + url.replace(/^\//, '')
      if (config.params) {
        const params = typeof config.paramsSerializer === 'function' ? config.paramsSerializer(config.params)
          : modules.qs.stringify(config.params, { arrayFormat: 'brackets', skipNulls: true })
        if (params) url += (url.includes('?') ? '&' : '?') + params
      }
      const raw = await new Promise((resolve, reject) => {
        host.http(url, { method: config.method, body: config.data, headers: config.headers, timeout: config.timeout },
          (error, response) => error ? reject(error) : resolve(response))
      })
      let data = raw.body
      if (config.responseType !== 'text') try { data = JSON.parse(data) } catch (_) {}
      const response = { data, status: raw.statusCode, statusText: raw.statusMessage, headers: raw.headers, config }
      if (config.validateStatus ? !config.validateStatus(response.status) : response.status < 200 || response.status >= 300)
        throw Object.assign(Error('HTTP ' + response.status), { response })
      return response
    }
    function request(options, config) {
      const opts = typeof options === 'string' ? { ...config, url: options } : options
      const merged = { ...defaults, ...opts, headers: { ...defaults.headers, ...opts.headers } }
      return interceptors.response.run(interceptors.request.run(Promise.resolve(merged)).then(dispatch))
    }
    Object.assign(request, { request, interceptors, defaults, create: config => axiosClient({ ...defaults, ...config }) })
    for (const method of ['get', 'delete', 'head', 'options'])
      request[method] = (url, config) => request({ ...config, url, method })
    for (const method of ['post', 'put', 'patch'])
      request[method] = (url, data, config) => request({ ...config, url, method, data })
    return request
  }
  globalThis.crypto = { getRandomValues(array) {
    new Int8Array(array.buffer, array.byteOffset, array.byteLength).set(host.utility('random', array.byteLength))
    return array
  } }
  for (const [name, factory] of Object.entries(libraries)) {
    const mod = { exports: {} }
    factory.call(globalThis, mod, mod.exports)
    modules[name] = mod.exports
  }
  modules.axios = axiosClient()
  for (const lib of Object.values(modules))
    Object.defineProperty(lib, 'default', { value: lib, configurable: true })
  globalThis.require = id => {
    if (Object.hasOwnProperty.call(modules, id)) return modules[id]
    throw Error('unsupported module ' + String(id).slice(0, 80))
  }
  globalThis.module = { exports: {} }
  globalThis.exports = module.exports
  const names = {
    search: [], getMediaSource: [], getLyric: [], getMusicInfo: [], getAlbumInfo: [], getArtistWorks: [],
    getMusicSheetInfo: ['getPlaylistInfo'], getTopLists: [], getTopListDetail: [],
    getRecommendSheetTags: ['getRecommendPlaylistTags'], getRecommendSheetsByTag: ['getRecommendPlaylistsByTag'],
    importMusicSheet: ['importPlaylist']
  }
  const read = () => {
    const plugin = module.exports.default || module.exports
    const methods = Object.create(null)
    for (const [key, newer] of Object.entries(names)) {
      const method = [...newer, key].find(k => typeof plugin[k] === 'function')
      if (method) methods[key] = method
    }
    return { plugin, methods }
  }
  globalThis.__boot = () => {
    const { plugin, methods } = read()
    const { platform, version, author, srcUrl } = plugin
    host.ready({ platform, version, author, srcUrl, methods: Object.keys(methods) })
  }
  host.serve(async ({ method, args }) => {
    const { plugin, methods } = read()
    if (!methods[method]) throw Error('missing method')
    if (method === 'search' && args[2] === 'sheet' &&
        (plugin.supportedSearchType?.includes('playlist') || typeof plugin.getPlaylistInfo === 'function'))
      args[2] = 'playlist'
    return { result: await plugin[methods[method]](...args) }
  })
})(__host, __libraries)
delete globalThis.__host
delete globalThis.__libraries
delete globalThis.__update
