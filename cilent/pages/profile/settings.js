const app = getApp()
const authApi = require('../../api/auth')
const config = require('../../utils/config')
const storage = require('../../utils/storage')
const i18n = require('../../utils/i18n')

Page({
  data: {
    loggedIn: false,
    showAbout: false,
    lang: i18n.getLang(),
    version: config.APP_VERSION
  },

  onShow() {
    const lang = i18n.getLang()
    const hasUser = Boolean(app.globalData.user || storage.getToken())
    this.setData({
      lang: lang,
      loggedIn: hasUser
    })
    if (wx.setNavigationBarTitle) {
      wx.setNavigationBarTitle({ title: lang === 'ko' ? '설정' : '设置' })
    }
  },

  onEditProfile() {
    wx.navigateTo({ url: '/pages/profile/edit' })
  },

  onLanguage() {
    wx.showActionSheet({
      itemList: ['简体中文', '조선어'],
      success: function (res) {
        const next = res.tapIndex === 1 ? 'ko' : 'zh'
        if (next === i18n.getLang()) return
        i18n.setLang(next)
        wx.reLaunch({ url: '/pages/profile/profile' })
      }
    })
  },

  onClearCache() {
    const isKo = this.data.lang === 'ko'
    wx.showModal({
      title: isKo ? '캐시 삭제' : '清除缓存',
      content: isKo
        ? '로컬 좋아요 상태와 AI 대화 기록을 정리합니다. 계정 정보에는 영향을 주지 않습니다.'
        : '将清理本地点赞状态和 AI 对话记录，不影响账号资料。',
      confirmText: isKo ? '삭제' : '清除',
      confirmColor: '#B8322E',
      success: function (res) {
        if (!res.confirm) return
        wx.removeStorageSync(config.STORAGE.LIKED)
        wx.removeStorageSync(config.STORAGE.AI_HISTORY)
        wx.removeStorageSync(config.STORAGE.AI_SESSIONS)
        wx.removeStorageSync(config.STORAGE.PENDING_Q)
        wx.removeStorageSync(config.STORAGE.PENDING_SESSION)
        wx.showToast({ title: isKo ? '캐시가 삭제되었습니다' : '缓存已清除', icon: 'none' })
      }
    })
  },

  openAbout() {
    this.setData({ showAbout: true })
  },

  closeAbout() {
    this.setData({ showAbout: false })
  },

  onLogout() {
    const isKo = this.data.lang === 'ko'
    wx.showModal({
      title: isKo ? '로그아웃' : '退出登录',
      content: isKo
        ? '로그아웃하면 민원 내역 등 개인 정보를 볼 수 없습니다. 언제든지 다시 로그인할 수 있습니다.'
        : '退出后将无法查看办件等个人信息，可随时重新登录。',
      confirmText: isKo ? '로그아웃' : '退出',
      confirmColor: '#B8322E',
      success: function (res) {
        if (!res.confirm) return
        authApi.logout().catch(function () {}).then(function () {
          app.logout()
          wx.showToast({ title: isKo ? '로그아웃되었습니다' : '已退出登录', icon: 'none' })
          setTimeout(function () {
            wx.reLaunch({ url: '/pages/profile/profile' })
          }, 250)
        })
      }
    })
  },

  noop() {}
})
