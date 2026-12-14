const app = getApp()
const pointsApi = require('../../api/points')
const i18n = require('../../utils/i18n')

Page({
  data: {
    lang: i18n.getLang(),
    tab: 'shop',
    loading: true,
    loadedOnce: false,
    needLogin: false,
    error: '',
    balance: 0,
    totalEarned: 0,
    totalRedeemed: 0,
    checkedInToday: false,
    level: '',
    pickupLocation: '',
    rules: [],
    gifts: [],
    ledger: [],
    redemptions: []
  },

  onLoad() {
    this.syncTitle()
    this.loadData()
  },

  onShow() {
    const lang = i18n.getLang()
    if (this.data.lang !== lang) this.setData({ lang: lang })
    this.syncTitle()
    if (this.data.loadedOnce) this.loadData()
  },

  onPullDownRefresh() {
    this.loadData(true)
  },

  syncTitle() {
    if (!wx.setNavigationBarTitle) return
    const ko = i18n.getLang() === 'ko'
    wx.setNavigationBarTitle({ title: ko ? '마을 포인트 마트' : '村务积分超市' })
  },

  loadData(isRefresh) {
    const self = this
    if (!app.globalData.user) {
      this.setData({ needLogin: true, loading: false })
      if (isRefresh) wx.stopPullDownRefresh()
      return
    }
    if (!this.data.loadedOnce) this.setData({ loading: true, error: '', needLogin: false })
    pointsApi.getOverview().then(function (res) {
      self.setData({
        loading: false,
        loadedOnce: true,
        needLogin: false,
        error: '',
        balance: res.balance || 0,
        totalEarned: res.totalEarned || 0,
        totalRedeemed: res.totalRedeemed || 0,
        checkedInToday: !!res.checkedInToday,
        level: res.level || '',
        pickupLocation: res.pickupLocation || '',
        rules: res.rules || [],
        gifts: res.gifts || [],
        ledger: res.ledger || [],
        redemptions: res.redemptions || []
      })
      if (isRefresh) wx.stopPullDownRefresh()
    }).catch(function (err) {
      if (err && err.code === 20001) {
        self.setData({ needLogin: true, loading: false })
      } else {
        self.setData({
          loading: false,
          error: (err && err.message) || (i18n.getLang() === 'ko' ? '불러오기 실패' : '加载失败，请重试')
        })
      }
      if (isRefresh) wx.stopPullDownRefresh()
    })
  },

  onGoLogin() {
    wx.switchTab({ url: '/pages/profile/profile' })
  },

  onTab(e) {
    const tab = e.currentTarget.dataset.tab
    if (tab && tab !== this.data.tab) this.setData({ tab: tab })
  },

  onCheckin() {
    const ko = i18n.getLang() === 'ko'
    if (this.data.checkedInToday) {
      wx.showToast({ title: ko ? '오늘은 이미 출석했습니다' : '今日已签到', icon: 'none' })
      return
    }
    const self = this
    wx.showLoading({ title: ko ? '처리 중…' : '签到中…', mask: true })
    pointsApi.checkin().then(function (res) {
      wx.hideLoading()
      wx.showToast({
        title: (res && res.message) || (ko ? '출석 완료 +5점' : '签到成功 +5 分'),
        icon: 'none',
        duration: 2000
      })
      self.loadData()
    }).catch(function (err) {
      wx.hideLoading()
      wx.showToast({ title: (err && err.message) || (ko ? '출석 실패' : '签到失败'), icon: 'none' })
    })
  },

  onRedeem(e) {
    const ds = e.currentTarget.dataset
    const id = ds.id
    const name = ds.name
    const cost = Number(ds.cost) || 0
    const ko = i18n.getLang() === 'ko'
    const gift = (this.data.gifts || []).filter(function (g) { return g.id === id })[0]
    if (!gift) return
    if (gift.stock <= 0) {
      wx.showToast({ title: ko ? '재고가 모두 소진되었습니다' : '该礼品已兑完', icon: 'none' })
      return
    }
    if (this.data.balance < cost) {
      wx.showToast({ title: ko ? '포인트가 부족합니다' : '当前积分不足', icon: 'none' })
      return
    }
    const self = this
    wx.showModal({
      title: ko ? '상품 교환 확인' : '确认兑换礼品',
      content: ko
        ? (cost + ' 포인트로 「' + name + '」을(를) 교환할까요?')
        : ('消耗 ' + cost + ' 积分兑换「' + name + '」？兑换后凭核销码到村部领取。'),
      confirmText: ko ? '교환하기' : '确认兑换',
      confirmColor: '#C4161C',
      success: function (res) {
        if (!res.confirm) return
        wx.showLoading({ title: ko ? '교환 중…' : '正在兑换…', mask: true })
        pointsApi.redeem(id).then(function (data) {
          wx.hideLoading()
          const code = data && data.redeem && data.redeem.redeemCode
          wx.showModal({
            title: ko ? '교환 완료' : '兑换成功',
            content: (data && data.message) || (code ? ('核销码：' + code) : '兑换成功'),
            confirmText: ko ? '교환 코드 보기' : '查看兑换码',
            showCancel: false,
            confirmColor: '#C4161C',
            success: function () {
              self.setData({ tab: 'vouchers' })
              self.loadData()
            }
          })
        }).catch(function (err) {
          wx.hideLoading()
          wx.showToast({ title: (err && err.message) || (ko ? '교환 실패' : '兑换失败'), icon: 'none' })
        })
      }
    })
  },

  onRuleTap(e) {
    const code = e.currentTarget.dataset.code
    const route = e.currentTarget.dataset.route
    if (code === 'checkin') {
      this.onCheckin()
      return
    }
    if (route) wx.navigateTo({ url: route })
  },

  onCopyCode(e) {
    const code = e.currentTarget.dataset.code
    if (!code) return
    const ko = i18n.getLang() === 'ko'
    wx.setClipboardData({
      data: code,
      success: function () {
        wx.showToast({ title: ko ? '코드가 복사되었습니다' : '核销码已复制', icon: 'none' })
      }
    })
  }
})
