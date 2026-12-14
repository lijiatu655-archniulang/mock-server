const request = require('../utils/request')

/** 服务黄页：GET /directory */
function getDirectory() {
  return request.get('/directory')
}

/** 就业招聘：GET /jobs */
function getJobs() {
  return request.get('/jobs')
}

/** 线上奶茶会：GET /tea-meetings */
function getTeaMeetings() {
  return request.get('/tea-meetings')
}

/** 报名线上奶茶会（落库 + 赠送村务积分）：POST /tea-meetings/{id}/signup */
function signupTeaMeeting(id) {
  return request.post('/tea-meetings/' + id + '/signup', {})
}

/** 取消报名线上奶茶会：DELETE /tea-meetings/{id}/signup */
function cancelTeaMeeting(id) {
  return request.del('/tea-meetings/' + id + '/signup')
}

module.exports = {
  getDirectory: getDirectory,
  getJobs: getJobs,
  getTeaMeetings: getTeaMeetings,
  signupTeaMeeting: signupTeaMeeting,
  cancelTeaMeeting: cancelTeaMeeting
}
