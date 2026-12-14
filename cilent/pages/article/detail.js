const contentApi = require('../../api/content')
const storage = require('../../utils/storage')
const systemApi = require('../../api/system')
const i18n = require('../../utils/i18n')
const wechat = require('../../utils/wechat')

Page({
  data: {
    id: '',
    article: null,
    loading: true,
    error: '',
    liked: false,
    likes: 0,
    views: 0,
    likeLoading: false,
    posterOpen: false,
    posterLoading: false,
    posterPath: ''
  },

  onLoad(options) {
    const id = (options && options.id) || ''
    this.setData({ id: id })
    if (options && options.fromShare) {
      systemApi.trackShare({
        scene: 'reflow',
        targetType: 'article',
        targetId: id,
        channel: options.channel || 'wx',
        sharerId: options.sharerId || ''
      })
    }
    this.loadArticle(id)
  },

  loadArticle(id) {
    const self = this
    if (!id) {
      this.setData({ loading: false, error: '缺少文章编号' })
      return
    }
    this.setData({ loading: true, error: '' })
    contentApi.getArticle(id).then(function (article) {
      const liked = storage.isLiked(id) || !!article.liked
      self.setData({
        article: article,
        loading: false,
        liked: liked,
        likes: article.likes,
        views: article.views
      })
      wx.setNavigationBarTitle({ title: article.columnName || '资讯详情' })
      systemApi.reportEvent('article_view', {
        articleId: id,
        columnId: article.columnId
      })
    }).catch(function (err) {
      self.setData({
        loading: false,
        error: err.message || '文章加载失败'
      })
    })
  },

  onLike() {
    const self = this
    if (this.data.likeLoading || !this.data.article) return
    const next = !this.data.liked
    this.setData({
      liked: next,
      likes: this.data.likes + (next ? 1 : -1),
      likeLoading: true
    })
    contentApi.likeArticle(this.data.id, next).then(function (res) {
      storage.markLiked(self.data.id, res.liked)
      self.setData({
        liked: res.liked,
        likes: res.likes,
        likeLoading: false
      })
      if (res.liked) {
        wx.showToast({ title: '点赞成功', icon: 'none' })
      }
    }).catch(function () {
      self.setData({
        liked: !next,
        likes: self.data.likes - (next ? 1 : -1),
        likeLoading: false
      })
      wx.showToast({ title: '操作失败，请重试', icon: 'none' })
    })
  },

  onPrev() {
    const prev = this.data.article && this.data.article.prev
    if (!prev) return
    wx.redirectTo({ url: '/pages/article/detail?id=' + prev.id })
  },

  onNext() {
    const next = this.data.article && this.data.article.next
    if (!next) return
    wx.redirectTo({ url: '/pages/article/detail?id=' + next.id })
  },

  onCall() {
    wx.makePhoneCall({
      phoneNumber: '043264216888'
    })
  },

  onOpenPoster() {
    const self = this
    const article = this.data.article
    if (!article || this.data.posterLoading) return
    const ko = i18n.getLang() === 'ko'
    this.setData({ posterOpen: true, posterLoading: true, posterPath: '' })
    const plain = String(article.summary || article.content || '')
      .replace(/<[^>]+>/g, ' ')
      .replace(/\s+/g, ' ')
      .trim()
    setTimeout(function () {
      wechat.generatePoster(self, '#articlePoster', {
        badge: ko ? '신원촌 정책 안내 카드' : '新源村情通 · 政策告知卡',
        subtitle: ko ? '가족과 이웃에게 바로 공유하세요' : '村务公开 · 惠民政策一键告知',
        title: article.title,
        summary: plain.slice(0, 120),
        targetId: 'article_' + self.data.id,
        meta: [
          (ko ? '출처: ' : '发布单位：') + (article.source || '新源村党群服务中心'),
          (ko ? '게시일: ' : '发布时间：') + (article.displayDate || ''),
          (ko ? '상담 전화: ' : '咨询热线：') + '0432-64216888'
        ]
      }).then(function (filePath) {
        self.setData({ posterPath: filePath, posterLoading: false })
        systemApi.trackShare({
          scene: 'poster',
          targetType: 'article',
          targetId: self.data.id,
          channel: 'poster_card',
          title: article.title
        })
      }).catch(function (err) {
        self.setData({ posterLoading: false, posterOpen: false })
        wx.showToast({ title: (err && err.message) || '海报生成失败', icon: 'none' })
      })
    }, 80)
  },

  onClosePoster() {
    this.setData({ posterOpen: false })
  },

  onSavePoster() {
    wechat.savePosterToAlbum(this.data.posterPath)
  },

  onPreviewPoster() {
    if (!this.data.posterPath) return
    wx.previewImage({ urls: [this.data.posterPath], current: this.data.posterPath })
  },

  noop() {},

  retry() {
    this.loadArticle(this.data.id)
  },

  onShareAppMessage() {
    const article = this.data.article
    const user = storage.getUser()
    systemApi.trackShare({
      scene: 'app_message',
      targetType: 'article',
      targetId: this.data.id,
      channel: 'wx_friend',
      title: article ? article.title : ''
    })
    return {
      title: article ? article.title : '新源村情通',
      path: '/pages/article/detail?id=' + this.data.id + '&fromShare=1&sharerId=' + ((user && user.id) || '')
    }
  },

  onShareTimeline() {
    const article = this.data.article
    const user = storage.getUser()
    systemApi.trackShare({
      scene: 'timeline',
      targetType: 'article',
      targetId: this.data.id,
      channel: 'wx_timeline',
      title: article ? article.title : ''
    })
    return {
      title: article ? article.title : '新源村情通',
      query: 'id=' + this.data.id + '&fromShare=1&sharerId=' + ((user && user.id) || '')
    }
  }
})
