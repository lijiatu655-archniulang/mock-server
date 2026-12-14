const govApi = require('../../api/gov')
const systemApi = require('../../api/system')
const storage = require('../../utils/storage')
const i18n = require('../../utils/i18n')
const wechat = require('../../utils/wechat')

const TYPE_LABEL = {
  text: '文本输入',
  idcard: '身份证号',
  select: '下拉选择',
  radio: '单选',
  date: '日期选择'
}

Page({
  data: {
    code: '',
    item: null,
    loading: true,
    error: '',
    faqOpen: -1,
    posterOpen: false,
    posterLoading: false,
    posterPath: ''
  },

  onLoad(options) {
    const code = (options && options.code) || ''
    this.setData({ code: code })
    if (options && options.fromShare) {
      systemApi.trackShare({
        scene: 'reflow',
        targetType: 'gov_item',
        targetId: code,
        channel: options.channel || 'wx',
        sharerId: options.sharerId || ''
      })
    }
    this.loadItem(code)
  },

  loadItem(code) {
    const self = this
    if (!code) {
      this.setData({ loading: false, error: '缺少事项编号' })
      return
    }
    this.setData({ loading: true, error: '' })
    govApi.getItem(code).then(function (item) {
      const formFields = (item.formFields || []).map(function (field) {
        return Object.assign({}, field, {
          typeLabel: TYPE_LABEL[field.type] || '文本输入'
        })
      })
      const fee = String(item.fee || '')
      let feeShort = fee
      if (fee.indexOf('免费') >= 0) feeShort = '免费'
      else if (fee.indexOf('380') >= 0) feeShort = '380 元/年'
      else if (fee.indexOf('200') >= 0) feeShort = '按档次'
      self.setData({
        item: Object.assign({}, item, {
          formFields: formFields,
          feeShort: feeShort,
          requiredCount: (item.materials || []).filter(function (m) {
            return m.required
          }).length
        }),
        loading: false
      })
      wx.setNavigationBarTitle({ title: item.shortName || '事项详情' })
      systemApi.reportEvent('gov_item_view', {
        code: code
      })
    }).catch(function (err) {
      self.setData({
        loading: false,
        error: err.message || '事项加载失败'
      })
    })
  },

  onCall() {
    const phone = (this.data.item && this.data.item.phone) || '043264216888'
    wx.makePhoneCall({
      phoneNumber: String(phone).replace(/[^0-9]/g, '')
    })
  },

  onOpenLocation() {
    const item = this.data.item
    wechat.openVillageLocation(
      (item && item.address) || '',
      (item && item.address) || ''
    )
  },

  onOpenPoster() {
    const self = this
    const item = this.data.item
    if (!item || this.data.posterLoading) return
    const ko = i18n.getLang() === 'ko'
    this.setData({ posterOpen: true, posterLoading: true, posterPath: '' })
    const mats = (item.materials || []).map(function (m) { return m.name }).slice(0, 4).join('、')
    const summary = (item.summary || '') + (mats ? ((ko ? ' / 필요 서류: ' : '；所需材料：') + mats) : '')
    setTimeout(function () {
      wechat.generatePoster(self, '#govPoster', {
        badge: ko ? '가족 대리 신청 안내 카드' : '新源村情通 · 亲情帮办卡',
        subtitle: ko ? '타지 자녀도 부모님 민원을 도와드릴 수 있어요' : '子女转发帮办 · 一次告知 · 少跑腿',
        title: item.name,
        summary: summary,
        targetId: 'gov_' + self.data.code,
        meta: [
          (ko ? '처리 기한: ' : '承诺时限：') + (item.promiseDays || 1) + (ko ? '영업일 · ' : ' 个工作日 · ') + (item.feeShort || ''),
          (ko ? '방문 주소: ' : '办理地址：') + (item.address || '新源村党群服务中心'),
          (ko ? '문의 전화: ' : '咨询电话：') + (item.phone || '0432-64216888')
        ]
      }).then(function (filePath) {
        self.setData({ posterPath: filePath, posterLoading: false })
        systemApi.trackShare({
          scene: 'poster',
          targetType: 'gov_item',
          targetId: self.data.code,
          channel: 'family_help_card',
          title: item.name
        })
      }).catch(function (err) {
        self.setData({ posterLoading: false, posterOpen: false })
        wx.showToast({ title: (err && err.message) || '告知卡生成失败', icon: 'none' })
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

  onApply() {
    wx.navigateTo({
      url: '/pages/gov/apply?code=' + this.data.code
    })
  },

  toggleFaq(e) {
    const index = Number(e.currentTarget.dataset.index)
    this.setData({
      faqOpen: this.data.faqOpen === index ? -1 : index
    })
  },

  retry() {
    this.loadItem(this.data.code)
  },

  onShareAppMessage() {
    const item = this.data.item
    const user = storage.getUser()
    systemApi.trackShare({
      scene: 'app_message',
      targetType: 'gov_item',
      targetId: this.data.code,
      channel: 'family_help',
      title: item ? item.name : ''
    })
    return {
      title: item ? ('帮家人办：' + item.name + ' · 办事指南') : '新源村政务服务',
      path: '/pages/gov/detail?code=' + this.data.code + '&fromShare=1&sharerId=' + ((user && user.id) || '')
    }
  },

  onShareTimeline() {
    const item = this.data.item
    const user = storage.getUser()
    systemApi.trackShare({
      scene: 'timeline',
      targetType: 'gov_item',
      targetId: this.data.code,
      channel: 'wx_timeline',
      title: item ? item.name : ''
    })
    return {
      title: item ? (item.name + ' · 新源村办事指南') : '新源村政务服务',
      query: 'code=' + this.data.code + '&fromShare=1&sharerId=' + ((user && user.id) || '')
    }
  }
})
