const app = getApp()
const aiApi = require('../../api/ai')
const storage = require('../../utils/storage')
const tts = require('../../utils/tts')
const i18n = require('../../utils/i18n')
const upload = require('../../utils/upload')

const WELCOME = '您好，我是新源村 AI 网格员“小贾”。医保缴费、养老参保、独生子女证、高龄补贴……村里的事都可以问我。\n\n我会尽量给出政策依据；查不到的我也会直说，不会编造。您也可以直接让我帮您查办件进度、填诉求报修表，或匹配家中老人的补贴资格。'
const WELCOME_KO = '안녕하세요, 신원촌 AI 그리드 담당자 \'소가\'입니다. 의료보험 납부, 양로보험, 외동자녀증, 고령수당 등 마을 일을 무엇이든 물어보세요.\n\n정책 근거를 함께 안내해 드리며, 민원 진행 조회·요청 자동 작성·어르신 수당 자격 확인도 바로 도와드립니다.'
const DISCLAIMER_ZH = 'AI 生成内容仅供参考，具体政策以官方发布为准。'
const DISCLAIMER_KO = 'AI 생성 내용은 참고용이며, 구체적인 정책은 공식 발표를 기준으로 합니다.'

function welcomeFor(lang) {
  return lang === 'ko' ? WELCOME_KO : WELCOME
}

function disclaimerFor(lang) {
  return lang === 'ko' ? DISCLAIMER_KO : DISCLAIMER_ZH
}

function deepClone(obj) {
  try {
    return JSON.parse(JSON.stringify(obj))
  } catch (e) {
    return obj
  }
}

function detectTextLang(text) {
  const s = String(text || '')
  if (/[\uAC00-\uD7A3]/.test(s) && !/[\u4E00-\u9FFF]/.test(s)) return 'ko'
  return 'zh'
}

function snapshotMsg(msg) {
  return deepClone({
    content: msg.content || '',
    trace: msg.trace || [],
    agentAction: msg.agentAction || null,
    refs: msg.refs || [],
    followUps: msg.followUps || []
  })
}

function needsTranslateFor(text, targetLang) {
  const s = String(text || '').trim()
  if (!s) return false
  if (!/[^\x00-\x7F]/.test(s)) return false
  if (targetLang === 'ko') return /[\u4E00-\u9FFF]/.test(s) || !/[\uAC00-\uD7A3]/.test(s)
  return /[\uAC00-\uD7A3]/.test(s)
}

const AGENT_DEMOS = [{
  id: 'ag1',
  tag: '查进度',
  tagKo: '진행 조회',
  text: '查一下我的办件和诉求进度',
  textKo: '내 민원과 요청 진행 상황 조회해 줘'
}, {
  id: 'ag2',
  tag: '帮填表',
  tagKo: '자동 작성',
  text: '三组26号东侧路灯坏了三天，帮我报修一下',
  textKo: '3조 26호 동쪽 가로등이 고장났는데 신고해 주세요'
}, {
  id: 'ag3',
  tag: '查补贴',
  tagKo: '수당 매칭',
  text: '看看我家老人能不能办高龄补贴',
  textKo: '우리 집 어르신 고령수당 신청할 수 있나요?'
}]

Page({
  data: {
    userAvatar: '王',
    messages: [],
    suggestions: [],
    agentDemos: AGENT_DEMOS,
    input: '',
    canSend: false,
    streaming: false,
    scrollInto: '',
    showScrollBottom: false,
    needLogin: false,
    disclaimer: DISCLAIMER_ZH,
    loadingSuggestions: true,
    translatingLang: false,
    ttsOn: false,
    ttsSpeaking: false,
    ttsIndex: -1,
    voiceMode: false,
    recording: false,
    recordCancel: false,
    recordSeconds: 0,
    voiceSheetOpen: false,
    voiceSheetTip: '',
    voiceSheetText: '',
    voiceQuickPhrases: [],
    photoSheetOpen: false,
    photoTempPath: '',
    photoHint: '',
    photoChipIndex: -1,
    photoChipsZh: [
      '帮我用大白话读这张通知',
      '帮我看需要带什么证件材料',
      '这是高龄补贴或医保单吗',
      '现场设施坏了帮我报修'
    ],
    photoChipsKo: [
      '이 공지문을 쉬운 말로 읽어 주세요',
      '어떤 서류가 필요한지 알려 주세요',
      '고령수당이나 의료보험 안내문인가요?',
      '현장 시설 고장 신고 도와주세요'
    ]
  },

  onLoad() {
    this.session = 0
    this.conversationId = ''
    this.sessionId = 's' + Date.now()
    this.sessionStartedAt = Date.now()
    this.atBottom = true
    this.scrollViewHeight = 0
    this.pageAlive = true
    const self = this
    this.ttsListener = function (state) {
      if (!self.pageAlive) return
      const patch = { ttsSpeaking: !!state.speaking }
      if (!state.speaking) patch.ttsIndex = -1
      self.setData(patch)
    }
    tts.subscribe(this.ttsListener)
    const user = app.globalData.user
    const curLang = i18n.getLang()
    this.userId = (user && user.id) || ''
    this.translateSeq = 0
    this.setData({
      lang: curLang,
      disclaimer: disclaimerFor(curLang),
      ttsOn: tts.isOn(),
      userAvatar: (user && user.avatarText) || '王',
      needLogin: !user,
      messages: [{
        id: 'welcome',
        role: 'assistant',
        content: welcomeFor(curLang),
        streaming: false,
        refs: [],
        feedback: '',
        followUps: [],
        error: false,
        stopped: false
      }]
    })
    this.loadSuggestions()
    if (user) {
      this.restoreActiveSessionIfNeeded()
    }
    // 不在 AI 页静默登录：未登录必须去个人中心选择登录方式
    if (app.ready) {
      const self = this
      app.ready.then(function () {
        self.syncLoginState()
      }).catch(function () {})
    }
  },

  onReady() {
    const self = this
    const query = wx.createSelectorQuery()
    query.select('.chat-scroll').boundingClientRect(function (rect) {
      if (rect) self.scrollViewHeight = rect.height
    }).exec()
  },

  onShow() {
    this.syncLoginState()
    if (this.data.needLogin) return
    const pendingSession = storage.getPendingSession()
    if (pendingSession) {
      storage.clearPendingSession()
      if (this.data.streaming) {
        this.session += 1
        this.stopStream(true)
      }
      this.restoreSession(pendingSession)
      return
    }
    this.restoreActiveSessionIfNeeded()
    this.ensureMessagesLocalized(i18n.getLang())
    const pending = storage.getPendingQuestion()
    if (!pending) return
    if (this.data.streaming) return
    storage.clearPendingQuestion()
    this.setData({
      input: pending,
      canSend: true
    })
    const self = this
    setTimeout(function () {
      self.sendQuestion(pending)
    }, 260)
  },

  isLoggedIn() {
    return !!(app.globalData.user)
  },

  restoreActiveSessionIfNeeded() {
    if (!this.isLoggedIn()) return
    if (this.data.streaming) return
    if (this.data.messages && this.data.messages.length > 1) return
    const activeId = storage.getActiveAiSessionId()
    if (!activeId) return
    const found = storage.getAiSessions().filter(function (item) {
      return item && item.id === activeId
    })[0]
    if (found && found.messages && found.messages.length) {
      this.restoreSession(found)
    }
  },

  syncLoginState() {
    const user = app.globalData.user
    const loggedIn = !!user
    const needLogin = !loggedIn
    const prevUserId = this.userId || ''
    const currentUserId = (user && user.id) || ''
    const switchedAccount = Boolean(prevUserId && currentUserId && prevUserId !== currentUserId)
    const loggedOutFromUser = Boolean(prevUserId && !currentUserId)
    const shouldResetChat = switchedAccount || loggedOutFromUser
    const nextAvatar = (user && user.avatarText) || '王'

    if (needLogin || shouldResetChat) {
      if (this.data.streaming || shouldResetChat) {
        this.session += 1
        this.stopStream(true)
      }
      if (shouldResetChat) {
        tts.stop()
        this.userId = currentUserId
        this.conversationId = ''
        this.sessionId = 's' + Date.now()
        this.sessionStartedAt = Date.now()
        this.atBottom = true
        this.setData({
          needLogin: needLogin,
          userAvatar: nextAvatar,
          messages: [{
            id: 'welcome-' + Date.now(),
            role: 'assistant',
            content: welcomeFor(i18n.getLang()),
            streaming: false,
            refs: [],
            feedback: '',
            followUps: [],
            error: false,
            stopped: false
          }],
          input: '',
          canSend: false,
          streaming: false,
          scrollInto: '',
          showScrollBottom: false
        })
        return
      }
    }
    if (!prevUserId && currentUserId) {
      this.userId = currentUserId
      this.restoreActiveSessionIfNeeded()
    }
    if (this.data.needLogin === needLogin && this.data.userAvatar === nextAvatar) return
    this.setData({
      needLogin: needLogin,
      userAvatar: nextAvatar,
      canSend: !needLogin && !!String(this.data.input || '').trim(),
      showScrollBottom: needLogin ? false : this.data.showScrollBottom
    })
  },

  showLoginGate() {
    this.setData({ needLogin: true, canSend: false })
  },

  onGoLogin() {
    app.globalData.skipAutoLogin = true
    wx.switchTab({ url: '/pages/profile/profile' })
  },

  restoreSession(session) {
    if (!session || !session.messages || !session.messages.length) return
    this.session += 1
    this.stopStream(true)
    this.sessionId = session.id || ('s' + Date.now())
    this.sessionStartedAt = session.createdAt || Date.now()
    this.conversationId = session.conversationId || ''
    storage.setActiveAiSessionId(this.sessionId)
    const messages = session.messages.filter(function (msg) {
      return msg && msg.role
    }).map(function (msg, index) {
      const msgLang = msg.lang || detectTextLang(msg.content)
      const cache = msg.i18nCache && typeof msg.i18nCache === 'object' ? deepClone(msg.i18nCache) : {}
      const item = {
        id: msg.id || ('restore_' + index),
        role: msg.role,
        content: msg.content || '',
        imageUrl: msg.imageUrl || '',
        streaming: false,
        refs: msg.refs || [],
        trace: msg.trace || [],
        traceOpen: false,
        agentAction: msg.agentAction || null,
        feedback: msg.feedback || '',
        followUps: msg.followUps || [],
        error: false,
        stopped: false,
        serverMessageId: msg.serverMessageId || '',
        question: msg.question || '',
        lang: msgLang,
        i18nCache: cache,
        at: msg.at || Date.now()
      }
      if (!item.i18nCache[msgLang]) item.i18nCache[msgLang] = snapshotMsg(item)
      return item
    })
    const curLang = i18n.getLang()
    this.atBottom = true
    this.setData({
      messages: [{
        id: 'welcome',
        role: 'assistant',
        content: welcomeFor(curLang),
        streaming: false,
        refs: [],
        feedback: '',
        followUps: [],
        error: false,
        stopped: false
      }].concat(messages),
      disclaimer: disclaimerFor(curLang),
      input: '',
      canSend: false,
      streaming: false,
      showScrollBottom: false
    })
    this.scrollToBottom(true)
    this.ensureMessagesLocalized(curLang)
  },

  /** 切换语言后自动将当前会话历史（正文、推理链、帮办卡片、引用）同步为目标语言并写入缓存 */
  ensureMessagesLocalized(targetLang) {
    const lang = targetLang === 'ko' ? 'ko' : 'zh'
    if (!this.isLoggedIn() || this.data.streaming) return
    if (this.data.translatingLang && this.translatingTargetLang === lang) return
    const list = (this.data.messages || []).slice()
    if (!list.length) return

    let changed = false
    if (String(list[0].id || '').indexOf('welcome') === 0 && list[0].content !== welcomeFor(lang)) {
      list[0] = Object.assign({}, list[0], { content: welcomeFor(lang) })
      changed = true
    }

    const pendingSet = {}
    const pendingTexts = []
    function collect(text) {
      const s = String(text || '')
      if (!needsTranslateFor(s, lang)) return
      if (!pendingSet[s]) {
        pendingSet[s] = true
        pendingTexts.push(s)
      }
    }

    const needMsgIndexes = []
    for (let i = 1; i < list.length; i += 1) {
      const msg = list[i]
      if (!msg || msg.streaming) continue
      const cache = msg.i18nCache && typeof msg.i18nCache === 'object' ? msg.i18nCache : {}
      const curMsgLang = msg.lang || detectTextLang(msg.content)
      if (!cache[curMsgLang]) cache[curMsgLang] = snapshotMsg(msg)

      if (cache[lang]) {
        const snap = deepClone(cache[lang])
        // 若缓存快照里仍残留未翻译的 refs/followUps/content，不直接跳过，继续收集补翻
        const snapDirty = needsTranslateFor(snap.content, lang)
          || (snap.refs || []).some(function (r) { return r && (needsTranslateFor(r.title, lang) || needsTranslateFor(r.source, lang)) })
          || (snap.followUps || []).some(function (f) { return needsTranslateFor(f, lang) })
        if (!snapDirty) {
          if (msg.lang !== lang) {
            list[i] = Object.assign({}, msg, snap, { lang: lang, i18nCache: cache })
            changed = true
          }
          continue
        }
        list[i] = Object.assign({}, msg, snap, { lang: lang, i18nCache: cache })
      }

      const curItem = list[i]
      const beforeLen = pendingTexts.length
      collect(curItem.content)
      ;(curItem.trace || []).forEach(function (st) {
        if (!st) return
        collect(st.title)
        collect(st.detail)
      })
      ;(curItem.refs || []).forEach(function (r) {
        if (!r) return
        collect(r.title)
        collect(r.source)
      })
      ;(curItem.followUps || []).forEach(function (f) { collect(f) })
      const act = curItem.agentAction
      if (act) {
        collect(act.badge)
        collect(act.title)
        collect(act.subtitle)
        collect(act.summary)
        collect(act.buttonText)
        collect(act.secondaryText)
        ;(act.fields || []).forEach(function (f) {
          if (!f) return
          collect(f.label)
          collect(f.value)
        })
        ;(act.items || []).forEach(function (it) {
          if (!it) return
          collect(it.kindLabel)
          collect(it.title)
          collect(it.statusLabel)
        })
        if (act.prefill && act.prefill.kind === 'request') {
          collect(act.prefill.title)
          collect(act.prefill.content)
          collect(act.prefill.location)
        }
      }
      if (pendingTexts.length > beforeLen) {
        needMsgIndexes.push(i)
      } else {
        cache[lang] = snapshotMsg(msg)
        list[i] = Object.assign({}, msg, { lang: lang, i18nCache: cache })
        changed = true
      }
    }

    if (changed) {
      this.setData({ messages: list, disclaimer: disclaimerFor(lang) })
    }
    if (!pendingTexts.length || !needMsgIndexes.length) {
      if (changed) this.saveSession()
      return
    }

    const seq = (this.translateSeq || 0) + 1
    this.translateSeq = seq
    this.translatingTargetLang = lang
    const self = this
    this.setData({ translatingLang: true })

    aiApi.translateTexts(pendingTexts.slice(0, 60), lang).then(function (res) {
      if (!self.pageAlive || seq !== self.translateSeq) return
      const translated = (res && Array.isArray(res.translations)) ? res.translations : []
      const map = {}
      for (let k = 0; k < Math.min(pendingTexts.length, translated.length); k += 1) {
        if (translated[k]) map[pendingTexts[k]] = translated[k]
      }
      function tr(s) {
        return (s && map[s]) ? map[s] : s
      }

      const nextList = (self.data.messages || []).slice()
      needMsgIndexes.forEach(function (idx) {
        const msg = nextList[idx]
        if (!msg || msg.streaming) return
        const cache = msg.i18nCache && typeof msg.i18nCache === 'object' ? deepClone(msg.i18nCache) : {}
        const origLang = msg.lang || detectTextLang(msg.content)
        if (!cache[origLang]) cache[origLang] = snapshotMsg(msg)

        const newTrace = (msg.trace || []).map(function (st) {
          return st ? Object.assign({}, st, { title: tr(st.title), detail: tr(st.detail) }) : st
        })
        const newRefs = (msg.refs || []).map(function (r) {
          return r ? Object.assign({}, r, { title: tr(r.title), source: tr(r.source) }) : r
        })
        const newFollowUps = (msg.followUps || []).map(function (f) { return tr(f) })
        let newAction = msg.agentAction ? deepClone(msg.agentAction) : null
        if (newAction) {
          newAction.badge = tr(newAction.badge)
          newAction.title = tr(newAction.title)
          newAction.subtitle = tr(newAction.subtitle)
          newAction.summary = tr(newAction.summary)
          newAction.buttonText = tr(newAction.buttonText)
          newAction.secondaryText = tr(newAction.secondaryText)
          if (Array.isArray(newAction.fields)) {
            newAction.fields = newAction.fields.map(function (f) {
              return f ? Object.assign({}, f, { label: tr(f.label), value: tr(f.value) }) : f
            })
          }
          if (Array.isArray(newAction.items)) {
            newAction.items = newAction.items.map(function (it) {
              return it ? Object.assign({}, it, {
                kindLabel: tr(it.kindLabel),
                title: tr(it.title),
                statusLabel: tr(it.statusLabel)
              }) : it
            })
          }
          if (newAction.prefill && newAction.prefill.kind === 'request') {
            newAction.prefill.title = tr(newAction.prefill.title)
            newAction.prefill.content = tr(newAction.prefill.content)
            newAction.prefill.location = tr(newAction.prefill.location)
          }
        }
        const updated = Object.assign({}, msg, {
          content: tr(msg.content),
          trace: newTrace,
          refs: newRefs,
          followUps: newFollowUps,
          agentAction: newAction,
          lang: lang
        })
        if (!(res && res.degraded)) {
          cache[lang] = snapshotMsg(updated)
        }
        updated.i18nCache = cache
        nextList[idx] = updated
      })

      self.setData({
        messages: nextList,
        translatingLang: false
      })
      self.saveSession()
    }).catch(function () {
      if (!self.pageAlive || seq !== self.translateSeq) return
      self.setData({ translatingLang: false })
    })
  },

  onChatScroll(e) {
    const detail = e.detail || {}
    if (!this.scrollViewHeight || !detail.scrollHeight) return
    const distance = detail.scrollHeight - detail.scrollTop - this.scrollViewHeight
    const atBottom = distance < 120
    this.atBottom = atBottom
    if (this.data.showScrollBottom !== !atBottom) {
      this.setData({ showScrollBottom: !atBottom })
    }
  },

  onScrollToBottom() {
    this.atBottom = true
    this.setData({ showScrollBottom: false })
    this.scrollToBottom(true)
  },

  onHistory() {
    if (!this.isLoggedIn()) {
      this.showLoginGate()
      return
    }
    this.saveSession()
    wx.navigateTo({ url: '/pages/ai/history' })
  },

  onHide() {
    tts.stop()
    this.cancelRecordingSilently()
    this.saveSession()
  },

  onUnload() {
    this.pageAlive = false
    tts.stop()
    this.cancelRecordingSilently()
    this.saveSession()
    this.session += 1
    this.stopStream(true)
  },

  /** 右上角声音开关：关闭后不再自动朗读，并立即停止当前朗读 */
  onToggleTts() {
    const next = tts.toggle()
    this.setData({ ttsOn: next, ttsSpeaking: false, ttsIndex: -1 })
    wx.showToast({
      title: next
        ? (this.data.lang === 'ko' ? '음성 읽기 켜짐' : '语音朗读已开启')
        : (this.data.lang === 'ko' ? '음성 읽기 꺼짐' : '语音朗读已关闭'),
      icon: 'none',
      duration: 1400
    })
  },

  /** 单条回答手动朗读 */
  onSpeakMessage(e) {
    const index = Number(e.currentTarget.dataset.index)
    const msg = this.data.messages[index]
    if (!msg || !msg.content) return
    if (this.data.ttsSpeaking && this.data.ttsIndex === index) {
      tts.stop()
      this.setData({ ttsSpeaking: false, ttsIndex: -1 })
      return
    }
    const lang = this.data.lang === 'ko' ? 'ko' : 'zh'
    this.setData({ ttsIndex: index })
    const ok = tts.speak(msg.content, { lang: lang })
    if (!ok) {
      this.setData({ ttsIndex: -1 })
      wx.showToast({
        title: this.data.lang === 'ko' ? '읽을 내용이 없습니다' : '没有可朗读的内容',
        icon: 'none'
      })
    }
  },

  /** 回答生成完成后，如果开着声音开关就自动朗读 */
  autoSpeak(text) {
    if (!this.data.ttsOn) return
    if (!text || !String(text).trim()) return
    const index = this.data.messages.length - 1
    this.setData({ ttsIndex: index })
    tts.speak(text, { lang: this.data.lang === 'ko' ? 'ko' : 'zh' })
  },

  saveSession() {
    const list = this.data.messages.filter(function (msg) {
      if (!msg || !msg.role) return false
      if (String(msg.id || '').indexOf('welcome') === 0) return false
      if (msg.role === 'assistant' && !msg.content) return false
      return true
    })
    if (!list.length) return
    const firstUser = list.filter(function (msg) {
      return msg.role === 'user'
    })[0]
    const title = String((firstUser && firstUser.content) || '新对话').slice(0, 30)
    const messages = list.map(function (msg, index) {
      return {
        id: msg.id || ('m_' + index),
        role: msg.role,
        content: msg.content || '',
        imageUrl: msg.imageUrl || '',
        refs: msg.refs || [],
        trace: msg.trace || [],
        agentAction: msg.agentAction || null,
        followUps: msg.followUps || [],
        feedback: msg.feedback || '',
        serverMessageId: msg.serverMessageId || '',
        question: msg.question || '',
        lang: msg.lang || detectTextLang(msg.content),
        i18nCache: msg.i18nCache || null,
        at: msg.at || Date.now()
      }
    })
    const session = {
      id: this.sessionId,
      title: title,
      createdAt: this.sessionStartedAt,
      updatedAt: Date.now(),
      conversationId: this.conversationId,
      messages: messages
    }
    const sessions = storage.getAiSessions().filter(function (item) {
      return item.id !== session.id
    })
    sessions.unshift(session)
    storage.setAiSessions(sessions)
    storage.setActiveAiSessionId(session.id)
  },

  loadSuggestions() {
    const self = this
    aiApi.getSuggestions().then(function (res) {
      const patch = {
        suggestions: res.list || [],
        disclaimer: res.disclaimer || self.data.disclaimer,
        loadingSuggestions: false
      }
      if (res.welcome && self.data.messages.length === 1 && self.data.messages[0].id === 'welcome') {
        patch['messages[0].content'] = res.welcome
      }
      self.setData(patch)
    }).catch(function () {
      self.setData({ loadingSuggestions: false })
    })
  },

  onInput(e) {
    const value = e.detail.value || ''
    this.setData({
      input: value,
      canSend: !!value.trim() && !this.data.streaming
    })
  },

  onSuggestion(e) {
    this.sendQuestion(e.currentTarget.dataset.text)
  },

  onFollowUp(e) {
    this.sendQuestion(e.currentTarget.dataset.text)
  },

  onSend() {
    if (this.data.streaming) return
    const text = this.data.input.trim()
    if (!text) {
      wx.showToast({ title: '先输入您想问的事', icon: 'none' })
      return
    }
    this.sendQuestion(text)
  },

  onSendOrStop() {
    if (this.data.streaming) {
      this.onStop()
      return
    }
    this.onSend()
  },

  sendQuestion(text) {
    const question = String(text || '').trim()
    if (!question) return
    tts.stop()
    if (!this.isLoggedIn()) {
      this.showLoginGate()
      wx.showToast({ title: '请先登录后使用 AI 小贾', icon: 'none' })
      return
    }
    if (this.data.streaming) {
      wx.showToast({ title: '小贾正在回答，请稍候', icon: 'none' })
      return
    }
    this.translateSeq = (this.translateSeq || 0) + 1
    const messages = this.data.messages.slice()
    const now = Date.now()
    const curLang = i18n.getLang()
    const uMsg = {
      id: 'u' + now,
      role: 'user',
      content: question,
      streaming: false,
      refs: [],
      trace: [],
      traceOpen: false,
      agentAction: null,
      feedback: '',
      followUps: [],
      error: false,
      lang: curLang,
      at: now
    }
    uMsg.i18nCache = {}
    uMsg.i18nCache[curLang] = snapshotMsg(uMsg)
    messages.push(uMsg)
    const aiIndex = messages.length
    messages.push({
      id: 'a' + now,
      role: 'assistant',
      content: '',
      streaming: true,
      refs: [],
      trace: [],
      traceOpen: false,
      agentAction: null,
      feedback: '',
      followUps: [],
      error: false,
      stopped: false,
      serverMessageId: '',
      question: question,
      at: now
    })
    this.atBottom = true
    this.setData({
      messages: messages,
      input: '',
      canSend: false,
      streaming: true,
      showScrollBottom: false
    })
    this.scrollToBottom(true)
    this.startStream(question, aiIndex, this.session)
  },

  startStream(question, aiIndex, session) {
    const self = this
    let buffer = ''
    let dirty = false
    let syncTimer = null
    let fellBack = false
    const startedAt = Date.now()

    function flush(force) {
      if (session !== self.session) return
      if (!dirty && !force) return
      dirty = false
      const key = 'messages[' + aiIndex + '].content'
      const payload = {}
      payload[key] = buffer
      self.setData(payload)
    }

    function schedule() {
      dirty = true
      if (syncTimer) return
      syncTimer = setTimeout(function () {
        syncTimer = null
        flush()
        self.scrollToBottom()
      }, 70)
    }

    function finalize(extra) {
      if (session !== self.session) return
      if (syncTimer) {
        clearTimeout(syncTimer)
        syncTimer = null
      }
      const data = Object.assign({
        content: buffer,
        streaming: false,
        stopped: false,
        error: false,
        refs: self.pendingRefs || [],
        trace: self.pendingTrace || [],
        agentAction: self.pendingAgentAction || null,
        followUps: self.pendingFollowUps || [],
        serverMessageId: self.pendingServerMessageId || '',
        latencyMs: Date.now() - startedAt
      }, extra || {})
      const key = 'messages[' + aiIndex + ']'
      const payload = {}
      const curLang = i18n.getLang()
      const merged = Object.assign({}, self.data.messages[aiIndex], data, { lang: curLang })
      merged.i18nCache = {}
      merged.i18nCache[curLang] = snapshotMsg(merged)
      payload[key] = merged
      self.setData(payload)
      self.setData({
        streaming: false,
        canSend: !!self.data.input.trim()
      })
      self.pendingRefs = []
      self.pendingTrace = []
      self.pendingAgentAction = null
      self.pendingFollowUps = []
      self.pendingServerMessageId = ''
      if (!data.error) self.saveSession()
      self.scrollToBottom()
      if (!data.error && !data.stopped && data.content) self.autoSpeak(data.content)
    }

    self.pendingRefs = []
    self.pendingTrace = []
    self.pendingAgentAction = null
    self.pendingFollowUps = []
    self.pendingServerMessageId = ''

    if (!self.isLoggedIn()) {
      finalize({ content: '请先登录后使用 AI 小贾。', error: true })
      return
    }
    if (session !== self.session) return
    if (!self.data.streaming) return
    self.currentTask = aiApi.chatStream({
        question: question,
        conversationId: self.conversationId,
        onMeta: function (meta) {
          if (session !== self.session) return
          if (meta && meta.conversationId) self.conversationId = meta.conversationId
          if (meta && meta.messageId) self.pendingServerMessageId = meta.messageId
          if (meta && Array.isArray(meta.trace) && meta.trace.length) {
            self.pendingTrace = meta.trace
            const payload = {}
            payload['messages[' + aiIndex + '].trace'] = meta.trace
            self.setData(payload)
          }
        },
        onDelta: function (chunk) {
          if (session !== self.session) return
          buffer += chunk
          schedule()
        },
        onRefs: function (refs) {
          if (session !== self.session) return
          const localized = i18n.localizeResponse(deepClone(refs || []))
          self.pendingRefs = localized
          const key = 'messages[' + aiIndex + '].refs'
          const payload = {}
          payload[key] = localized
          self.setData(payload)
        },
        onAction: function (action) {
          if (session !== self.session) return
          if (!action) return
          self.pendingAgentAction = action
          const payload = {}
          payload['messages[' + aiIndex + '].agentAction'] = action
          self.setData(payload)
          self.scrollToBottom()
        },
        onDone: function (info) {
          if (session !== self.session) return
          self.pendingFollowUps = (info && info.followUps) || []
          if (info && Array.isArray(info.trace) && info.trace.length) {
            self.pendingTrace = info.trace
          }
          if (info && info.agentAction) {
            self.pendingAgentAction = info.agentAction
          }
          if (info && info.messageId && !self.pendingServerMessageId) {
            self.pendingServerMessageId = info.messageId
          }
          finalize({
            stopped: !!(info && info.stopped)
          })
          self.currentTask = null
        },
        onError: function (err) {
          if (session !== self.session) return
          self.currentTask = null
          const message = (err && err.message) || 'AI 服务暂时不可用'
          // SSE 失败时自动降级到同步接口，避免用户看到空白
          if (!buffer && !fellBack) {
            fellBack = true
            aiApi.chat({
              question: question,
              conversationId: self.conversationId
            }).then(function (res) {
              if (session !== self.session) return
              if (res.conversationId) self.conversationId = res.conversationId
              self.pendingServerMessageId = res.messageId || ''
              self.pendingRefs = res.refs || []
              self.pendingTrace = res.trace || []
              self.pendingAgentAction = res.agentAction || null
              self.pendingFollowUps = res.followUps || []
              finalize({
                content: res.answer || '',
                degraded: true,
                error: false
              })
            }).catch(function (chatErr) {
              if (session !== self.session) return
              if (chatErr && (chatErr.code === 20002 || chatErr.code === 40001)) {
                self.conversationId = ''
              }
              finalize({
                content: '抱歉，AI 服务暂时不可用。您可以稍后重试，或拨打村党群服务中心电话 0432-64216888。',
                error: true
              })
            })
            return
          }
          finalize({
            content: buffer || ('抱歉，' + message + '。您可以稍后重试，或拨打村党群服务中心电话 0432-64216888。'),
            error: !buffer
          })
        }
      })
  },

  stopStream(silent) {
    if (this.currentTask) {
      this.currentTask.abort()
      this.currentTask = null
    }
    if (!silent && this.data.streaming) {
      this.setData({ streaming: false, canSend: !!this.data.input.trim() })
    }
  },

  onStop() {
    if (!this.data.streaming) return
    this.session += 1
    this.stopStream(false)
    this.markPendingStopped()
    this.saveSession()
    wx.showToast({ title: '已停止生成', icon: 'none' })
  },

  markPendingStopped() {
    const list = this.data.messages
    for (let i = list.length - 1; i >= 0; i -= 1) {
      const msg = list[i]
      if (msg.role === 'assistant' && msg.streaming) {
        const key = 'messages[' + i + ']'
        const payload = {}
        payload[key + '.streaming'] = false
        payload[key + '.stopped'] = !!msg.content
        if (!msg.content) {
          payload[key + '.content'] = '已停止生成。您可以继续问其他问题。'
        }
        this.setData(payload)
        return
      }
    }
  },

  onFeedback(e) {
    if (!this.isLoggedIn()) {
      this.showLoginGate()
      return
    }
    const ds = e.currentTarget.dataset
    const index = Number(ds.index)
    const type = ds.type
    const msg = this.data.messages[index]
    if (!msg) return
    if (msg.feedback === type) return
    const self = this
    const key = 'messages[' + index + '].feedback'
    const payload = {}
    payload[key] = type
    this.setData(payload)
    this.saveSession()
    if (!msg.serverMessageId) {
      wx.showToast({ title: '感谢您的反馈', icon: 'none' })
      return
    }
    aiApi.feedback(msg.serverMessageId, type).then(function () {
      wx.showToast({ title: '感谢您的反馈', icon: 'none' })
    }).catch(function () {
      wx.showToast({ title: '反馈已记录', icon: 'none' })
    })
  },

  onCopy(e) {
    const text = e.currentTarget.dataset.text || ''
    if (!text) return
    wx.setClipboardData({
      data: text,
      success: function () {
        wx.showToast({ title: '已复制', icon: 'none' })
      }
    })
  },

  onRefTap(e) {
    const route = e.currentTarget.dataset.route
    if (!route) return
    wx.navigateTo({ url: route })
  },

  onToggleTrace(e) {
    const index = Number(e.currentTarget.dataset.index)
    const msg = this.data.messages[index]
    if (!msg || !msg.trace || !msg.trace.length) return
    const payload = {}
    payload['messages[' + index + '].traceOpen'] = !msg.traceOpen
    this.setData(payload)
  },

  onAgentPrimary(e) {
    const index = Number(e.currentTarget.dataset.index)
    const msg = this.data.messages[index]
    const action = msg && msg.agentAction
    if (!action || !action.route) return
    if (action.prefill) {
      storage.setAgentPrefill(action.prefill)
    }
    wx.navigateTo({ url: action.route })
  },

  onAgentLink(e) {
    const route = e.currentTarget.dataset.route
    if (!route) return
    wx.navigateTo({ url: route })
  },

  onRetry(e) {
    const question = e.currentTarget.dataset.question
    if (question) this.sendQuestion(question)
  },

  onRegenerate(e) {
    if (!this.isLoggedIn()) {
      this.showLoginGate()
      return
    }
    if (this.data.streaming) return
    const index = Number(e.currentTarget.dataset.index)
    const msg = this.data.messages[index]
    if (!msg || msg.role !== 'assistant' || !msg.question) return
    this.session += 1
    this.stopStream(true)
    const messages = this.data.messages.slice(0, index)
    const now = Date.now()
    const aiIndex = messages.length
    messages.push({
      id: 'a' + now,
      role: 'assistant',
      content: '',
      streaming: true,
      refs: [],
      trace: [],
      traceOpen: false,
      agentAction: null,
      feedback: '',
      followUps: [],
      error: false,
      stopped: false,
      serverMessageId: '',
      question: msg.question,
      at: now
    })
    this.atBottom = true
    this.setData({
      messages: messages,
      streaming: true,
      canSend: false,
      showScrollBottom: false
    })
    this.scrollToBottom(true)
    this.startStream(msg.question, aiIndex, this.session)
  },

  onNewChat() {
    tts.stop()
    if (!this.isLoggedIn()) {
      this.showLoginGate()
      return
    }
    const self = this
    wx.showModal({
      title: '开始新对话',
      content: '当前对话内容将被清空，确定继续吗？',
      confirmText: '新对话',
      confirmColor: '#C4161C',
      success: function (res) {
        if (!res.confirm) return
        self.saveSession()
        storage.clearActiveAiSessionId()
        self.session += 1
        self.stopStream(true)
        self.conversationId = ''
        self.sessionId = 's' + Date.now()
        self.sessionStartedAt = Date.now()
        self.atBottom = true
        self.translateSeq = (self.translateSeq || 0) + 1
        self.setData({
          messages: [{
            id: 'welcome-' + Date.now(),
            role: 'assistant',
            content: welcomeFor(i18n.getLang()),
            streaming: false,
            refs: [],
            feedback: '',
            followUps: [],
            error: false,
            stopped: false
          }],
          translatingLang: false,
          input: '',
          canSend: false,
          streaming: false,
          scrollInto: '',
          showScrollBottom: false
        })
      }
    })
  },

  scrollToBottom(force) {
    if (!force && this.atBottom === false) {
      if (!this.data.showScrollBottom) this.setData({ showScrollBottom: true })
      return
    }
    if (!force && this.scrollLock) return
    this.scrollLock = true
    const self = this
    setTimeout(function () {
      self.scrollLock = false
      self.setData({ scrollInto: '' }, function () {
        wx.nextTick(function () {
          self.setData({ scrollInto: 'chat-bottom' })
        })
      })
    }, force ? 30 : 90)
  },

  onShareAppMessage() {
    return {
      title: '新源小贾 · 村里的 AI 网格员',
      path: '/pages/ai/ai'
    }
  },

  /* ---------- 模块四：适老化语音提问 + 拍照读通知 ---------- */
  onStopProp() {},

  onPreviewMsgImage(e) {
    const src = e.currentTarget.dataset.src
    if (!src) return
    wx.previewImage({ current: src, urls: [src] })
  },

  defaultVoicePhrases(ko) {
    return ko
      ? [
        '올해 의료보험은 어떻게 납부하나요?',
        '내 민원과 요청 진행 상황 조회해 줘',
        '3조 26호 동쪽 가로등이 고장났는데 신고해 주세요',
        '우리 집 어르신 고령수당 신청할 수 있나요?'
      ]
      : [
        '今年医保怎么缴，什么时候截止？',
        '查一下我的办件和诉求进度',
        '三组26号东侧路灯坏了三天，帮我报修一下',
        '看看我家老人能不能办高龄补贴'
      ]
  },

  onQuickVoiceEntry() {
    if (!this.isLoggedIn()) {
      this.showLoginGate()
      return
    }
    if (!this.data.voiceMode) {
      this.onToggleVoiceMode()
    }
    const ko = i18n.getLang() === 'ko'
    wx.showToast({
      title: ko ? '아래 버튼을 길게 눌러 말씀하세요' : '请按住下方“按住说话”按钮提问',
      icon: 'none',
      duration: 2000
    })
  },

  onToggleVoiceMode() {
    if (!this.isLoggedIn()) {
      this.showLoginGate()
      return
    }
    const next = !this.data.voiceMode
    this.setData({ voiceMode: next })
    if (next && wx.getSetting) {
      wx.getSetting({
        success: function (res) {
          if (res.authSetting && res.authSetting['scope.record'] === undefined && wx.authorize) {
            wx.authorize({ scope: 'scope.record', fail: function () {} })
          }
        }
      })
    }
  },

  ensureRecorder() {
    if (this.recorderReady) return this.recorder
    if (typeof wx.getRecorderManager !== 'function') return null
    const recorder = wx.getRecorderManager()
    const self = this
    recorder.onStop(function (res) {
      self.clearRecordTimer()
      const ignore = self.ignoreNextRecordStop
      self.ignoreNextRecordStop = false
      if (!self.pageAlive) return
      self.setData({ recording: false, recordCancel: false, recordSeconds: 0 })
      if (ignore) return
      const duration = (res && res.duration) || (Date.now() - (self.voiceStartedAt || Date.now()))
      if (duration < 500 || !res || !res.tempFilePath) {
        wx.showToast({
          title: i18n.getLang() === 'ko' ? '말씀 시간이 너무 짧습니다' : '说话时间太短，请按住再说一次',
          icon: 'none'
        })
        return
      }
      self.handleVoiceFile(res.tempFilePath, duration)
    })
    recorder.onError(function () {
      self.clearRecordTimer()
      if (!self.pageAlive) return
      self.setData({ recording: false, recordCancel: false, recordSeconds: 0 })
      const ko = i18n.getLang() === 'ko'
      self.openVoiceConfirmSheet(
        ko
          ? '마이크를 사용할 수 없거나 권한이 거부되었습니다. 아래 자주 묻는 음성 질문을 선택하거나 직접 입력해 주세요.'
          : '当前设备暂未开启麦克风权限，可直接点选下方老人常用语音问句，或输入文字发送给小贾。',
        self.defaultVoicePhrases(ko)
      )
    })
    this.recorder = recorder
    this.recorderReady = true
    return recorder
  },

  clearRecordTimer() {
    if (this.recordTimer) {
      clearInterval(this.recordTimer)
      this.recordTimer = null
    }
  },

  cancelRecordingSilently() {
    this.clearRecordTimer()
    if (this.data.recording && this.recorder) {
      this.ignoreNextRecordStop = true
      try { this.recorder.stop() } catch (e) {}
    }
    if (this.data.recording) {
      this.setData({ recording: false, recordCancel: false, recordSeconds: 0 })
    }
  },

  onVoiceStart(e) {
    if (!this.isLoggedIn()) {
      this.showLoginGate()
      return
    }
    if (this.data.streaming) {
      wx.showToast({
        title: i18n.getLang() === 'ko' ? '답변 생성 중입니다' : '小贾正在回答，请稍候',
        icon: 'none'
      })
      return
    }
    tts.stop()
    const recorder = this.ensureRecorder()
    const ko = i18n.getLang() === 'ko'
    if (!recorder) {
      this.openVoiceConfirmSheet(
        ko ? '현재 환경에서는 녹음을 지원하지 않습니다. 아래 질문을 선택해 주세요.' : '当前环境不支持直接录音，可点选下方常用问句直接提问。',
        this.defaultVoicePhrases(ko)
      )
      return
    }
    const touch = (e.touches && e.touches[0]) || {}
    this.voiceTouchY = touch.clientY || 0
    this.voiceStartedAt = Date.now()
    this.ignoreNextRecordStop = false
    this.setData({ recording: true, recordCancel: false, recordSeconds: 1 })
    this.clearRecordTimer()
    const self = this
    this.recordTimer = setInterval(function () {
      if (!self.data.recording) return
      const sec = Math.min(60, Math.max(1, Math.round((Date.now() - self.voiceStartedAt) / 1000)))
      self.setData({ recordSeconds: sec })
    }, 500)
    try {
      recorder.start({
        duration: 30000,
        sampleRate: 16000,
        numberOfChannels: 1,
        encodeBitRate: 48000,
        format: 'mp3'
      })
    } catch (err) {
      this.clearRecordTimer()
      this.setData({ recording: false, recordCancel: false, recordSeconds: 0 })
      this.openVoiceConfirmSheet(
        ko ? '녹음을 시작하지 못했습니다. 아래 질문을 선택해 보세요.' : '录音启动失败，您可以直接点选下方常用语音问句。',
        this.defaultVoicePhrases(ko)
      )
    }
  },

  onVoiceMove(e) {
    if (!this.data.recording) return
    const touch = (e.touches && e.touches[0]) || {}
    const movedUp = (this.voiceTouchY - (touch.clientY || 0)) > 60
    if (movedUp !== this.data.recordCancel) {
      this.setData({ recordCancel: movedUp })
    }
  },

  onVoiceEnd() {
    if (!this.data.recording) return
    this.clearRecordTimer()
    const cancelled = !!this.data.recordCancel
    const duration = Date.now() - (this.voiceStartedAt || Date.now())
    if (cancelled || duration < 500) {
      this.ignoreNextRecordStop = true
      this.setData({ recording: false, recordCancel: false, recordSeconds: 0 })
      if (this.recorder) {
        try { this.recorder.stop() } catch (e) {}
      }
      const ko = i18n.getLang() === 'ko'
      wx.showToast({
        title: cancelled
          ? (ko ? '취소되었습니다' : '已取消录音')
          : (ko ? '말씀 시간이 너무 짧습니다' : '说话时间太短'),
        icon: 'none'
      })
      return
    }
    this.setData({ recording: false, recordCancel: false })
    if (this.recorder) {
      try { this.recorder.stop() } catch (e) {}
    }
  },

  onVoiceCancel() {
    this.cancelRecordingSilently()
  },

  handleVoiceFile(filePath, durationMs) {
    const self = this
    const ko = i18n.getLang() === 'ko'
    wx.showLoading({ title: ko ? '음성 인식 중…' : '正在识别语音…', mask: true })
    aiApi.transcribeAudio(filePath, durationMs).then(function (res) {
      wx.hideLoading()
      if (!self.pageAlive) return
      const text = String((res && res.text) || '').trim()
      if (text) {
        self.sendQuestion(text)
        return
      }
      self.openVoiceConfirmSheet(
        (res && res.message) || (ko ? '질문 내용을 확인해 주세요.' : '请确认或选择您要提问的内容'),
        (res && Array.isArray(res.quickPhrases) && res.quickPhrases.length)
          ? res.quickPhrases
          : self.defaultVoicePhrases(ko)
      )
    }).catch(function (err) {
      wx.hideLoading()
      if (!self.pageAlive) return
      self.openVoiceConfirmSheet(
        (err && err.message) || (ko ? '음성 인식에 실패했습니다. 아래 질문을 선택해 보세요.' : '语音识别暂不可用，请点选下方常用语音问句或手动确认'),
        self.defaultVoicePhrases(ko)
      )
    })
  },

  openVoiceConfirmSheet(tip, phrases) {
    const ko = i18n.getLang() === 'ko'
    this.setData({
      voiceSheetOpen: true,
      voiceSheetTip: tip || '',
      voiceSheetText: '',
      voiceQuickPhrases: (phrases && phrases.length) ? phrases : this.defaultVoicePhrases(ko)
    })
  },

  onCloseVoiceSheet() {
    this.setData({ voiceSheetOpen: false })
  },

  onVoiceSheetInput(e) {
    this.setData({ voiceSheetText: e.detail.value || '' })
  },

  onPickVoicePhrase(e) {
    const text = String(e.currentTarget.dataset.text || '').trim()
    if (!text) return
    this.setData({ voiceSheetOpen: false, voiceSheetText: '' })
    this.sendQuestion(text)
  },

  onSubmitVoiceSheet() {
    const text = String(this.data.voiceSheetText || '').trim()
    if (!text) {
      wx.showToast({
        title: i18n.getLang() === 'ko' ? '질문을 입력하거나 아래에서 선택해 주세요' : '请先输入或点选一个问题',
        icon: 'none'
      })
      return
    }
    this.setData({ voiceSheetOpen: false, voiceSheetText: '' })
    this.sendQuestion(text)
  },

  onPickPhotoAsk() {
    if (!this.isLoggedIn()) {
      this.showLoginGate()
      return
    }
    if (this.data.streaming) {
      wx.showToast({
        title: i18n.getLang() === 'ko' ? '답변 생성 중입니다' : '小贾正在回答，请稍候',
        icon: 'none'
      })
      return
    }
    const self = this
    wx.chooseMedia({
      count: 1,
      mediaType: ['image'],
      sourceType: ['camera', 'album'],
      sizeType: ['compressed'],
      success: function (res) {
        const file = res.tempFiles && res.tempFiles[0]
        if (!file || !file.tempFilePath) return
        self.setData({
          photoSheetOpen: true,
          photoTempPath: file.tempFilePath,
          photoHint: '',
          photoChipIndex: -1
        })
      }
    })
  },

  onClosePhotoSheet() {
    this.setData({ photoSheetOpen: false, photoTempPath: '', photoHint: '', photoChipIndex: -1 })
  },

  onSelectPhotoChip(e) {
    const idx = Number(e.currentTarget.dataset.index)
    const text = String(e.currentTarget.dataset.text || '')
    this.setData({ photoChipIndex: idx, photoHint: text })
  },

  onPhotoHintInput(e) {
    this.setData({ photoHint: e.detail.value || '', photoChipIndex: -1 })
  },

  readFileBase64(filePath) {
    return new Promise(function (resolve) {
      if (!filePath || typeof wx.getFileSystemManager !== 'function') {
        resolve('')
        return
      }
      wx.getFileSystemManager().readFile({
        filePath: filePath,
        encoding: 'base64',
        success: function (res) {
          resolve((res && res.data) || '')
        },
        fail: function () {
          resolve('')
        }
      })
    })
  },

  onSubmitPhotoAsk() {
    const tempPath = this.data.photoTempPath
    if (!tempPath) return
    const ko = i18n.getLang() === 'ko'
    const hint = String(this.data.photoHint || '').trim()
    const caption = hint || (ko ? '이 사진을 보고 쉬운 말로 설명해 주세요' : '请帮我看看这张照片，用大白话讲讲重点')

    tts.stop()
    this.translateSeq = (this.translateSeq || 0) + 1
    const curLang = i18n.getLang()
    const now = Date.now()
    const messages = this.data.messages.slice()
    const userIndex = messages.length
    const uMsg = {
      id: 'u' + now,
      role: 'user',
      content: caption,
      imageUrl: tempPath,
      streaming: false,
      refs: [],
      trace: [],
      traceOpen: false,
      agentAction: null,
      feedback: '',
      followUps: [],
      error: false,
      lang: curLang,
      at: now
    }
    uMsg.i18nCache = {}
    uMsg.i18nCache[curLang] = snapshotMsg(uMsg)
    messages.push(uMsg)

    const aiIndex = messages.length
    messages.push({
      id: 'a' + now,
      role: 'assistant',
      content: '',
      streaming: true,
      loadingText: ko ? '사진을 분석해 쉬운 말로 정리하는 중…' : '正在识图并整理大白话…',
      refs: [],
      trace: [],
      traceOpen: false,
      agentAction: null,
      feedback: '',
      followUps: [],
      error: false,
      stopped: false,
      serverMessageId: '',
      question: caption,
      at: now
    })

    this.atBottom = true
    this.setData({
      photoSheetOpen: false,
      photoTempPath: '',
      photoHint: '',
      photoChipIndex: -1,
      messages: messages,
      streaming: true,
      canSend: false,
      showScrollBottom: false
    })
    this.scrollToBottom(true)

    const self = this
    const session = this.session
    const mimeType = /\.png$/i.test(tempPath) ? 'image/png' : 'image/jpeg'

    Promise.all([
      this.readFileBase64(tempPath),
      upload.uploadFile(tempPath, 'ai_vision', 'notice_' + now).then(function (f) {
        return (f && f.url) || ''
      }).catch(function () { return '' })
    ]).then(function (pair) {
      const b64 = pair[0] || ''
      const fileUrl = pair[1] || ''
      if (fileUrl && self.pageAlive && session === self.session) {
        const upPatch = {}
        upPatch['messages[' + userIndex + '].imageUrl'] = fileUrl
        self.setData(upPatch)
      }
      return aiApi.analyzeVision({
        scene: 'notice_read',
        imageBase64: b64,
        fileUrl: fileUrl,
        mimeType: mimeType,
        hint: hint
      })
    }).then(function (res) {
      if (!self.pageAlive || session !== self.session) return
      const localizedRefs = i18n.localizeResponse(deepClone((res && res.refs) || []))
      const content = (res && res.answer) || (ko ? '사진 분석이 완료되었습니다.' : '照片解读已完成。')
      const merged = Object.assign({}, self.data.messages[aiIndex], {
        content: content,
        streaming: false,
        loadingText: '',
        refs: localizedRefs,
        trace: (res && res.trace) || [],
        agentAction: (res && res.agentAction) || null,
        followUps: (res && res.followUps) || [],
        error: false,
        stopped: false,
        lang: curLang
      })
      merged.i18nCache = {}
      merged.i18nCache[curLang] = snapshotMsg(merged)
      const patch = {
        streaming: false,
        canSend: !!self.data.input.trim()
      }
      patch['messages[' + aiIndex + ']'] = merged
      self.setData(patch)
      self.saveSession()
      self.scrollToBottom(true)
      self.autoSpeak(content)
    }).catch(function (err) {
      if (!self.pageAlive || session !== self.session) return
      const errMsg = (err && err.message) || (ko
        ? '사진 분석에 실패했습니다. 잠시 후 다시 시도하거나 0432-64216888로 문의해 주세요.'
        : '识图暂时不可用，请稍后重试或直接拨打村党群服务中心电话 0432-64216888。')
      const patch = {
        streaming: false,
        canSend: !!self.data.input.trim()
      }
      patch['messages[' + aiIndex + '].content'] = errMsg
      patch['messages[' + aiIndex + '].streaming'] = false
      patch['messages[' + aiIndex + '].loadingText'] = ''
      patch['messages[' + aiIndex + '].error'] = true
      self.setData(patch)
      self.scrollToBottom(true)
    })
  }
})
