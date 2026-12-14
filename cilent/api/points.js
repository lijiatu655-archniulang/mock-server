const request = require('../utils/request')

/** 村务积分总览 + 礼品超市 + 明细 + 核销码：GET /points */
function getOverview() {
  return request.get('/points')
}

/** 每日村务签到 +5 积分：POST /points/checkin */
function checkin() {
  return request.post('/points/checkin', {})
}

/** 积分兑换礼品：POST /points/redeem */
function redeem(giftId) {
  return request.post('/points/redeem', { giftId: giftId })
}

module.exports = {
  getOverview: getOverview,
  checkin: checkin,
  redeem: redeem
}
