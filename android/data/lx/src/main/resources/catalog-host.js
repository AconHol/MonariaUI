// The MusicFree plugin interface: CommonJS modules, the app's side of a plugin (env, storage) and the calls into it.
((host, web, { library, store, variables }) => {
  const modules = Object.create(null)
  const load = name => {
    const mod = { exports: {} }
    const source = library(name)
    Function('module', 'exports', 'require', source).call(mod.exports, mod, mod.exports, globalThis.require)
    return mod.exports
  }

  // axios itself, with its requests made by the app
  const client = () => {
    const axios = load('axios'), { AxiosError } = axios
    const send = config => new Promise((resolve, reject) => {
      const request = { responseURL: '', res: { responseUrl: '' } }
      const fail = (message, code, more) => reject(Object.assign(new AxiosError(message, code, config, request, more?.response), more))
      const url = axios.getUri(config)
      if (!/^https?:\/\//i.test(url)) return fail('Invalid URL: ' + url.slice(0, 200), AxiosError.ERR_INVALID_URL)
      const headers = config.headers, packed = config.data instanceof FormData || config.data instanceof Blob ? web.pack(config.data) : { body: config.data }
      if (packed.type && (packed.whole || !headers.has('Content-Type'))) headers.set('Content-Type', packed.type)
      if (config.auth) headers.set('Authorization', 'Basic ' + btoa(unescape(encodeURIComponent((config.auth.username || '') + ':' + (config.auth.password || '')))))
      const raw = config.responseType === 'arraybuffer' || config.responseType === 'blob'
      const start = Date.now()
      let stopped
      const cancel = host.http(url, {
        method: config.method, body: packed.body ?? undefined, headers: headers.toJSON(true), timeout: config.timeout, binary: raw, charset: true,
        redirects: config.maxRedirects !== 0, cookies: config.withCredentials === undefined ? 'auto' : config.withCredentials ? 'both' : 'none'
      }, (error, reply) => {
        config.cancelToken?.unsubscribe(stop)
        config.signal?.removeEventListener?.('abort', stop)
        if (stopped) return reject(stopped)
        if (error) return config.timeout && Date.now() - start >= config.timeout
          ? fail(config.timeoutErrorMessage || `timeout of ${config.timeout}ms exceeded`, AxiosError.ECONNABORTED, { cause: error })
          : fail('Network Error', AxiosError.ERR_NETWORK, { cause: error })
        request.responseURL = request.res.responseUrl = reply.url
        request.status = reply.statusCode
        const names = { ...reply.headers }
        if (reply.cookies?.length) names['set-cookie'] = reply.cookies
        const response = {
          data: config.responseType === 'arraybuffer' ? reply.body.buffer
            : config.responseType === 'blob' ? new Blob([reply.body], { type: names['content-type'] }) : reply.body,
          status: reply.statusCode, statusText: reply.statusMessage, headers: names, config, request
        }
        if (!config.validateStatus || config.validateStatus(response.status)) return resolve(response)
        fail('Request failed with status code ' + response.status,
          response.status < 500 ? AxiosError.ERR_BAD_REQUEST : AxiosError.ERR_BAD_RESPONSE, { response })
      })
      function stop(reason) {
        stopped = !reason || reason.type ? new axios.CanceledError(null, config, request) : reason
        cancel()
      }
      config.cancelToken?.subscribe(stop)
      if (config.signal) config.signal.aborted ? stop() : config.signal.addEventListener?.('abort', stop)
    })
    axios.defaults.adapter = send
    return axios
  }

  const area = kind => host.native({
    getItem(key) { return store('get', kind, String(key), '') ?? null },
    setItem(key, value) {
      if (!store('set', kind, String(key), typeof value === 'string' ? value : JSON.stringify(value) ?? 'null')) console.warn('storage is full', String(key))
    },
    removeItem(key) { store('remove', kind, String(key), '') }
  })
  const storage = Object.assign(area('local'), { session: area('session') })
  // (an old module some plugins still name: there is nothing of the app's cookies to be had)
  const empty = async () => ({}), no = async () => false
  const cookies = { get: empty, getAll: empty, getFromResponse: empty, set: no, setFromResponse: no, flush: async () => {}, clearAll: no, clearByName: no, removeSessionCookies: no }

  const makers = { axios: client, 'musicfree/storage': () => storage, '@musicfree/storage': () => storage, '@react-native-cookies/cookies': () => cookies }
  for (const name of ['crypto-js', 'dayjs', 'big-integer', 'qs', 'he', 'cheerio', 'webdav']) makers[name] = () => load(name)
  const require = id => {
    if (!(id in modules)) {
      if (!Object.hasOwn(makers, id)) throw Error('unsupported module ' + String(id).slice(0, 80))
      const lib = modules[id] = makers[id]()
      if (!Object.hasOwn(lib, 'default')) Object.defineProperty(lib, 'default', { value: lib, configurable: true })
    }
    return modules[id]
  }

  const lang = globalThis.__lang
  const env = Object.freeze({
    os: 'android', appVersion: '1.0.2', lang, capabilities: Object.freeze({ structuredLyric: true }),
    getUserVariables() { return JSON.parse(variables()) },
    get userVariables() { return JSON.parse(variables()) }
  })
  let buffer
  Object.defineProperty(globalThis, 'Buffer', { configurable: true, get: () => buffer ||= load('buffer').Buffer, set(value) { buffer = value } })
  Object.assign(globalThis, {
    require, __musicfree_require: require, env, window: globalThis, self: globalThis, global: globalThis,
    process: { platform: 'android', version: '1.0.2', env, nextTick: (callback, ...args) => queueMicrotask(() => callback(...args)), ensurePluginInitialized: async () => {} },
    module: { exports: {} }
  })
  globalThis.exports = module.exports

  const names = {
    search: [], getMediaSource: [], getLyric: [], getMusicInfo: [], getAlbumInfo: [], getArtistWorks: [],
    getMusicSheetInfo: ['getPlaylistInfo'], getTopLists: [], getTopListDetail: [],
    getRecommendSheetTags: ['getRecommendPlaylistTags'], getRecommendSheetsByTag: ['getRecommendPlaylistsByTag'],
    importMusicSheet: ['importPlaylist']
  }
  const read = () => {
    const plugin = module.exports.platform === undefined && module.exports.default || module.exports
    const methods = Object.create(null)
    for (const [key, newer] of Object.entries(names)) {
      const method = [...newer, key].find(k => typeof plugin[k] === 'function')
      if (method) methods[key] = method
    }
    return { plugin, methods }
  }
  globalThis.__boot = () => {
    const { plugin, methods } = read()
    const { platform, version, author, srcUrl, userVariables } = plugin
    host.ready({ platform, version, author, srcUrl, methods: Object.keys(methods),
      userVariables: (Array.isArray(userVariables) ? userVariables : []).filter(v => v && typeof v.key === 'string')
        .map(({ key, name, hint, type }) => ({ key, name, hint, type })) })
  }

  // playlists were called sheets: a plugin that does not say which it knows is asked both ways, once
  let sheets
  const search = async (plugin, [query, page, type, ...rest]) => {
    const types = plugin.supportedSearchType
    // few plugins look for lyrics as such; the songs they find have them too
    if (type === 'lyric' && !(Array.isArray(types) && types.includes('lyric'))) type = 'music'
    if (type !== 'sheet') return plugin.search(query, page, type, ...rest)
    if (Array.isArray(types)) return plugin.search(query, page, types.includes('playlist') ? 'playlist' : 'sheet')
    if (sheets) return plugin.search(query, page, sheets)
    let error, answer
    for (const word of ['playlist', 'sheet']) try {
      const found = await plugin.search(query, page, word)
      if (found?.data?.length) { sheets = word; return found }
      if (found?.data) answer ||= found
    } catch (e) { error = e }
    if (error && !answer) throw error
    return answer || { isEnd: true, data: [] }
  }
  host.serve(async ({ method, args }) => {
    const { plugin, methods } = read()
    if (!methods[method]) throw Error('missing method')
    return { result: await (method === 'search' ? search(plugin, args) : plugin[methods[method]](...args)) }
  })
})(__host, __web, { library: __library, store: __store, variables: __variables })
for (const name of ['__host', '__web', '__library', '__store', '__variables', '__lang', '__update']) delete globalThis[name]
