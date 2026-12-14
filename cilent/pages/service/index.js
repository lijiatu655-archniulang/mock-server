const app = getApp()
const serviceApi = require('../../api/service')
const i18n = require('../../utils/i18n')

const TABS = [{
  key: 'directory',
  name: '服务黄页',
  title: '服务黄页',
  icon: '电',
  sub: '水电气暖',
  nameKo: '서비스 전화번호부',
  subKo: '수도·전기·가스·난방'
}, {
  key: 'jobs',
  name: '就业招聘',
  title: '就业招聘',
  icon: '岗',
  sub: '家门口的工作',
  nameKo: '취업 채용',
  subKo: '집 근처 일자리'
}, {
  key: 'tea',
  name: '线上奶茶会',
  title: '线上奶茶会',
  icon: '茶',
  sub: '议村里的事',
  nameKo: '온라인 간담회',
  subKo: '마을 의제 논의'
}]

const TEA_LOCAL = {
  t1: {
    title: '入冬取暖和防一氧化碳中毒',
    date: '2026-11-20 19:30',
    location: '新源村党群服务中心二楼',
    host: '村两委 · 网格员',
    summary: '东北入冬早，一起议煤炉取暖、一氧化碳报警器安装、独居老人和脱贫户上门检查。',
    agenda: ['通报全村取暖方式和隐患排查情况', '议报警器安装、煤炉通风和秸秆禁烧', '确定网格员包保到户名单和上门时间']
  },
  t2: {
    title: '医保缴费扫尾和老人代缴',
    date: '2026-12-05 19:30',
    location: '新源村党群服务中心一楼便民窗口',
    host: '村医保专干 刘芳',
    summary: '2026 年度医保集中缴费到 12 月 31 日，议外出务工、老人和断保人员怎么缴、谁帮着代缴。',
    agenda: ['演示“吉林税务社保缴费”小程序', '统计需要上门代缴的老人和断保人员', '确定集中代缴和补缴提醒时间']
  },
  t3: {
    title: '玉米储存和卖粮那些事',
    date: '2026-11-08 19:30',
    location: '新源村党群服务中心二楼',
    host: '村新时代文明实践站 · 种植大户',
    summary: '秋收后玉米露天存放容易返潮、霉变，一起议储粮、测水、卖粮渠道和电商助农。',
    agenda: ['通报今年玉米产量和收购行情', '议庭院储粮、防霉防鼠和测水卖粮', '商量电商直播和合作社统一销售']
  }
}

function localizeTea(item, lang) {
  if (lang === 'ko') return item
  const local = TEA_LOCAL[item.id]
  return local ? Object.assign({}, item, local) : item
}

Page({
  data: {
    tabs: TABS,
    tab: 'directory',
    directoryGroups: [],
    jobs: [],
    teas: [],
    signed: {},
    stats: {
      services: 0,
      jobs: 0,
      teas: 0
    },
    loading: true,
    error: ''
  },

  onLoad(options) {
    const tab = (options && options.tab) || 'directory'
    this.setTab(tab)
    this.loadAll()
  },

  onPullDownRefresh() {
    this.loadAll(true)
  },

  setTab(tab) {
    const current = TABS.filter(function (item) {
      return item.key === tab
    })[0] || TABS[0]
    this.setData({ tab: current.key })
    const ko = i18n.getLang() === 'ko'
    wx.setNavigationBarTitle({ title: ko ? current.nameKo : current.title })
  },

  onTabTap(e) {
    this.setTab(e.currentTarget.dataset.tab)
  },

  loadAll(isRefresh) {
    const self = this
    if (!this.loadedOnce) this.setData({ loading: true, error: '' })
    Promise.all([
      serviceApi.getDirectory(),
      serviceApi.getJobs(),
      serviceApi.getTeaMeetings()
    ]).then(function (results) {
      const directory = results[0]
      const directoryList = directory.list || []
      const groups = (directory.categories || []).map(function (category) {
        return {
          name: category,
          list: directoryList.filter(function (item) {
            return item.category === category
          })
        }
      }).filter(function (group) {
        return group.list.length
      })
      const jobs = results[1].list || []
      const lang = i18n.getLang()
      const signedMap = {}
      const teas = (results[2].list || []).map(function (item) {
        const total = Number(item.total) || 0
        const joined = Number(item.joined) || 0
        const isSigned = !!item.signed
        if (isSigned) signedMap[item.id] = true
        return Object.assign({}, localizeTea(item, lang), {
          signed: isSigned,
          percent: total > 0 ? Math.min(100, Math.round((joined / total) * 100)) : 0
        })
      })
      self.setData({
        directoryGroups: groups,
        jobs: jobs,
        teas: teas,
        signed: signedMap,
        stats: {
          services: directoryList.length,
          jobs: jobs.length,
          teas: teas.length
        },
        tabs: TABS.map(function (item) {
          const count = item.key === 'directory' ? directoryList.length
            : item.key === 'jobs' ? jobs.length : teas.length
          return Object.assign({}, item, { count: count })
        }),
        loading: false,
        error: ''
      })
      self.loadedOnce = true
      if (isRefresh) wx.stopPullDownRefresh()
    }).catch(function (err) {
      self.setData({
        loading: false,
        error: err.message || '便民服务加载失败'
      })
      if (isRefresh) wx.stopPullDownRefresh()
    })
  },

  onCall(e) {
    const phone = e.currentTarget.dataset.phone
    if (!phone) return
    wx.makePhoneCall({
      phoneNumber: String(phone).replace(/[^0-9]/g, '')
    })
  },

  onSignup(e) {
    const id = e.currentTarget.dataset.id
    const ko = i18n.getLang() === 'ko'
    const current = this.data.teas.filter(function (item) {
      return item.id === id
    })[0]
    if (!current || current.status !== '报名中') return
    if (!app.globalData.user) {
      wx.showModal({
        title: ko ? '로그인이 필요합니다' : '请先登录',
        content: ko ? '간담회 신청 및 마을 포인트 적립은 로그인 후 이용할 수 있습니다.' : '报名线上奶茶会并领取村务积分，请先前往个人中心登录。',
        confirmText: ko ? '로그인' : '去登录',
        confirmColor: '#C4161C',
        success: function (res) {
          if (res.confirm) wx.switchTab({ url: '/pages/profile/profile' })
        }
      })
      return
    }
    const self = this
    if (current.signed) {
      wx.showModal({
        title: ko ? '신청 취소' : '您已报名',
        content: ko ? '이 간담회 신청을 취소하시겠습니까?' : '您已报名该场线上奶茶会，如需取消可点击下方确认。',
        confirmText: ko ? '신청 취소' : '取消报名',
        cancelText: ko ? '유지' : '保留报名',
        confirmColor: '#C4161C',
        success: function (res) {
          if (!res.confirm) return
          wx.showLoading({ title: ko ? '취소 중…' : '取消中…', mask: true })
          serviceApi.cancelTeaMeeting(id).then(function (data) {
            wx.hideLoading()
            self.applyTeaUpdate(id, data.joined, data.total, false)
            wx.showToast({ title: (data && data.message) || (ko ? '취소되었습니다' : '已取消报名'), icon: 'none' })
          }).catch(function (err) {
            wx.hideLoading()
            wx.showToast({ title: (err && err.message) || (ko ? '취소 실패' : '取消失败'), icon: 'none' })
          })
        }
      })
      return
    }
    if (Number(current.total) > 0 && Number(current.joined) >= Number(current.total)) {
      wx.showToast({ title: ko ? '정원이 모두 찼습니다' : '报名人数已满', icon: 'none' })
      return
    }
    wx.showLoading({ title: ko ? '신청 중…' : '正在报名…', mask: true })
    serviceApi.signupTeaMeeting(id).then(function (data) {
      wx.hideLoading()
      self.applyTeaUpdate(id, data.joined, data.total, true)
      wx.showToast({
        title: (data && data.message) || (ko ? '신청 완료! +15 포인트' : '报名成功，获赠 +15 村务积分'),
        icon: 'none',
        duration: 2400
      })
    }).catch(function (err) {
      wx.hideLoading()
      wx.showToast({ title: (err && err.message) || (ko ? '신청 실패' : '报名失败，请重试'), icon: 'none' })
    })
  },

  applyTeaUpdate(id, joinedVal, totalVal, signedFlag) {
    const teas = this.data.teas.map(function (item) {
      if (item.id !== id) return item
      const joined = typeof joinedVal === 'number' ? joinedVal : (Number(item.joined) || 0)
      const total = typeof totalVal === 'number' && totalVal > 0 ? totalVal : (Number(item.total) || 0)
      return Object.assign({}, item, {
        joined: joined,
        percent: total > 0 ? Math.min(100, Math.round((joined / total) * 100)) : 0,
        signed: !!signedFlag
      })
    })
    const signed = Object.assign({}, this.data.signed)
    if (signedFlag) signed[id] = true
    else delete signed[id]
    this.setData({ teas: teas, signed: signed })
  },

  retry() {
    this.loadAll()
  }
})
