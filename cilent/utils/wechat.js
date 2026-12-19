const config = require('./config')
const i18n = require('./i18n')
const systemApi = require('../api/system')

// 吉林省吉林市永吉县口前镇新源村党群服务中心坐标
const VILLAGE_CENTER = {
  latitude: 43.6718,
  longitude: 126.5612,
  name: '新源村党群服务中心',
  nameKo: '신원촌 당군민봉사센터',
  address: '吉林省吉林市永吉县口前镇新源村村部一楼',
  addressKo: '지린성 지린시 융지현 커우첸진 신원촌 촌위원회 1층'
}

/** 唤起微信原生地图选点（诉求/报修定位） */
function chooseMapLocation() {
  const ko = i18n.getLang() === 'ko'
  return new Promise(function (resolve, reject) {
    if (!wx.chooseLocation) {
      reject(new Error(ko ? '현재 환경에서는 지도 선택을 지원하지 않습니다' : '当前环境不支持地图选点'))
      return
    }
    wx.chooseLocation({
      latitude: VILLAGE_CENTER.latitude,
      longitude: VILLAGE_CENTER.longitude,
      success: function (res) {
        const name = (res && res.name) ? String(res.name).trim() : ''
        const addr = (res && res.address) ? String(res.address).trim() : ''
        const text = name && addr && addr.indexOf(name) < 0
          ? (name + '（' + addr + '）')
          : (name || addr)
        resolve({
          text: text.slice(0, 50),
          name: name,
          address: addr,
          latitude: res.latitude,
          longitude: res.longitude
        })
      },
      fail: function (err) {
        const msg = (err && err.errMsg) || ''
        if (/cancel/i.test(msg)) {
          resolve(null)
          return
        }
        if (/auth deny|authorize/i.test(msg)) {
          wx.showModal({
            title: ko ? '위치 권한이 필요합니다' : '需要开启定位权限',
            content: ko
              ? '지도에서 위치를 선택하려면 설정에서 위치 권한을 허용해 주세요.'
              : '请在小程序设置中允许使用位置信息，即可在地图上精准选点。',
            confirmText: ko ? '설정 열기' : '去设置',
            confirmColor: '#B8322E',
            success: function (m) {
              if (m.confirm && wx.openSetting) wx.openSetting()
            }
          })
          resolve(null)
          return
        }
        reject(new Error(ko ? '지도 선택에 실패했습니다. 직접 입력해 주세요' : '地图选点暂不可用，可直接手动填写地点'))
      }
    })
  })
}

/** 唤起微信内置地图导航（村党群服务中心 / 诉求事发地） */
function openVillageLocation(customName, customAddress, lat, lng) {
  const ko = i18n.getLang() === 'ko'
  if (!wx.openLocation) {
    wx.showToast({ title: ko ? '지도 내비게이션을 사용할 수 없습니다' : '当前环境暂不支持地图导航', icon: 'none' })
    return
  }
  const latitude = Number(lat) || VILLAGE_CENTER.latitude
  const longitude = Number(lng) || VILLAGE_CENTER.longitude
  const name = customName || (ko ? VILLAGE_CENTER.nameKo : VILLAGE_CENTER.name)
  const address = customAddress || (ko ? VILLAGE_CENTER.addressKo : VILLAGE_CENTER.address)
  wx.openLocation({
    latitude: latitude,
    longitude: longitude,
    name: String(name).slice(0, 40),
    address: String(address).slice(0, 80),
    scale: 16,
    fail: function () {
      wx.showToast({ title: ko ? '지도를 열지 못했습니다' : '打开地图失败，请重试', icon: 'none' })
    }
  })
}

/**
 * 微信订阅消息：提交办件/诉求前引导开启进度提醒。
 * - 若 config.SUBSCRIBE_TMPL_ID 已配置正式模板 ID，则直接调真实 wx.requestSubscribeMessage；
 * - 若演示环境尚未配模板 ID，则平滑弹窗确认并记录订阅状态，绝不阻断提交流程。
 */
function requestProgressSubscribe(bizType) {
  const ko = i18n.getLang() === 'ko'
  const tmplId = (config.SUBSCRIBE_TMPL_ID && String(config.SUBSCRIBE_TMPL_ID).trim()) || ''

  return new Promise(function (resolve) {
    if (tmplId && wx.requestSubscribeMessage) {
      wx.requestSubscribeMessage({
        tmplIds: [tmplId],
        success: function (res) {
          const accepted = res && res[tmplId] === 'accept'
          resolve({ status: accepted ? 'accept' : 'reject', templateId: tmplId })
        },
        fail: function () {
          resolve({ status: 'skip', templateId: tmplId })
        }
      })
      return
    }
    wx.showModal({
      title: ko ? '처리 진행 위챗 알림 신청' : '开启办理进度微信提醒',
      content: ko
        ? '접수·답변·완료 시 위챗 서비스 알림으로 바로 알려드릴까요?'
        : '受理、回复或办结时，是否通过微信服务通知第一时间提醒您？',
      confirmText: ko ? '알림 허용' : '允许提醒',
      cancelText: ko ? '나중에' : '暂不需要',
      confirmColor: '#B8322E',
      success: function (res) {
        resolve({ status: res.confirm ? 'simulated' : 'reject', templateId: 'demo_progress_notice' })
      },
      fail: function () {
        resolve({ status: 'skip', templateId: 'demo_progress_notice' })
      }
    })
  })
}

function saveSubscribeResult(bizType, bizId, subResult) {
  if (!subResult || subResult.status === 'skip') return Promise.resolve(null)
  return systemApi.recordSubscribe({
    bizType: bizType,
    bizId: bizId || '',
    templateId: subResult.templateId || '',
    status: subResult.status
  })
}

/** Canvas 文本自动换行绘制工具 */
function drawWrappedText(ctx, text, x, y, maxWidth, lineHeight, maxLines) {
  const chars = String(text || '').replace(/\s+/g, ' ').trim().split('')
  let line = ''
  let lineCount = 0
  let curY = y
  for (let i = 0; i < chars.length; i += 1) {
    const test = line + chars[i]
    if (ctx.measureText(test).width > maxWidth && line) {
      lineCount += 1
      if (lineCount >= maxLines) {
        ctx.fillText(line.slice(0, Math.max(1, line.length - 1)) + '…', x, curY)
        return curY + lineHeight
      }
      ctx.fillText(line, x, curY)
      line = chars[i]
      curY += lineHeight
    } else {
      line = test
    }
  }
  if (line) {
    ctx.fillText(line, x, curY)
    curY += lineHeight
  }
  return curY
}

/** 绘制圆角矩形 */
function drawRoundRect(ctx, x, y, w, h, r) {
  ctx.beginPath()
  ctx.moveTo(x + r, y)
  ctx.lineTo(x + w - r, y)
  ctx.arcTo(x + w, y, x + w, y + r, r)
  ctx.lineTo(x + w, y + h - r)
  ctx.arcTo(x + w, y + h, x + w - r, y + h, r)
  ctx.lineTo(x + r, y + h)
  ctx.arcTo(x, y + h, x, y + h - r, r)
  ctx.lineTo(x, y + r)
  ctx.arcTo(x, y, x + r, y, r)
  ctx.closePath()
}

/** 绘制确定性视觉二维码矩阵（用于演示政策告知卡/亲情帮办卡的触达码区域） */
function drawVisualQr(ctx, x, y, size, seedText) {
  const cells = 15
  const cell = size / cells
  let hash = 2166136261
  const s = String(seedText || 'xinyuan')
  for (let i = 0; i < s.length; i += 1) {
    hash ^= s.charCodeAt(i)
    hash = Math.imul(hash, 16777619)
  }
  ctx.fillStyle = '#FFFFFF'
  ctx.fillRect(x - 4, y - 4, size + 8, size + 8)
  ctx.fillStyle = '#1F2329'

  function drawFinder(fx, fy) {
    ctx.fillRect(x + fx * cell, y + fy * cell, 4 * cell, 4 * cell)
    ctx.fillStyle = '#FFFFFF'
    ctx.fillRect(x + (fx + 0.7) * cell, y + (fy + 0.7) * cell, 2.6 * cell, 2.6 * cell)
    ctx.fillStyle = '#B8322E'
    ctx.fillRect(x + (fx + 1.3) * cell, y + (fy + 1.3) * cell, 1.4 * cell, 1.4 * cell)
    ctx.fillStyle = '#1F2329'
  }
  drawFinder(0, 0)
  drawFinder(cells - 4, 0)
  drawFinder(0, cells - 4)

  for (let r = 0; r < cells; r += 1) {
    for (let c = 0; c < cells; c += 1) {
      const inFinder = (r < 5 && c < 5) || (r < 5 && c >= cells - 5) || (r >= cells - 5 && c < 5)
      if (inFinder) continue
      const bit = ((hash >>> ((r * 7 + c * 13) % 24)) ^ (r * 3 + c * 5)) & 1
      if (bit) {
        ctx.fillRect(x + c * cell + 0.5, y + r * cell + 0.5, cell - 1, cell - 1)
      }
    }
  }
}

/**
 * 生成政策告知卡 / 亲情帮办海报图片（Canvas 2D）
 * @returns Promise<string> 临时图片路径
 */
function generatePoster(pageInstance, selector, options) {
  const opts = options || {}
  const ko = i18n.getLang() === 'ko'
  const W = 340
  const H = 500

  return new Promise(function (resolve, reject) {
    const query = wx.createSelectorQuery().in(pageInstance)
    query.select(selector).fields({ node: true, size: true }).exec(function (res) {
      const target = res && res[0]
      if (!target || !target.node) {
        reject(new Error(ko ? '포스터 캔버스를 초기화하지 못했습니다' : '海报画布未就绪，请重试'))
        return
      }
      const canvas = target.node
      const ctx = canvas.getContext('2d')
      const dpr = (wx.getWindowInfo ? wx.getWindowInfo().pixelRatio : 2) || 2
      canvas.width = W * dpr
      canvas.height = H * dpr
      ctx.scale(dpr, dpr)

      // 背景底色（柔暖米白）
      ctx.fillStyle = '#F7F5F2'
      ctx.fillRect(0, 0, W, H)

      // 顶部雅致朱砂红报头
      const grad = ctx.createLinearGradient(0, 0, W, 130)
      grad.addColorStop(0, '#8F221F')
      grad.addColorStop(1, '#C43D38')
      ctx.fillStyle = grad
      ctx.fillRect(0, 0, W, 122)

      // 装饰柔光圆
      ctx.fillStyle = 'rgba(255,255,255,0.08)'
      ctx.beginPath()
      ctx.arc(W - 26, 24, 68, 0, Math.PI * 2)
      ctx.fill()

      // 标签胶囊
      drawRoundRect(ctx, 22, 22, 146, 24, 12)
      ctx.fillStyle = 'rgba(255,255,255,0.18)'
      ctx.fill()
      ctx.fillStyle = '#FEF3C7'
      ctx.font = 'bold 11px sans-serif'
      ctx.fillText(opts.badge || (ko ? '신원촌 정황통 · 정책 카드' : '新源村情通 · 政策告知卡'), 32, 38)

      // 报头主副标题
      ctx.fillStyle = '#FFFFFF'
      ctx.font = 'bold 20px sans-serif'
      ctx.fillText(ko ? '신원촌 마을 서비스' : '吉林永吉 · 新源村情通', 22, 76)
      ctx.fillStyle = 'rgba(255,255,255,0.86)'
      ctx.font = '12px sans-serif'
      ctx.fillText(opts.subtitle || (ko ? '가족과 이웃에게 바로 공유하세요' : '村务公开 · 在线办事 · 亲情帮办'), 22, 99)

      // 中部白色卡片
      drawRoundRect(ctx, 18, 108, W - 36, 266, 14)
      ctx.fillStyle = '#FFFFFF'
      ctx.fill()
      ctx.strokeStyle = '#EAE2DC'
      ctx.lineWidth = 1
      ctx.stroke()

      // 正文标题
      ctx.fillStyle = '#1F2329'
      ctx.font = 'bold 17px sans-serif'
      let y = drawWrappedText(ctx, opts.title || '新源村村务政策告知', 34, 142, W - 68, 24, 2)

      // 分割线
      y += 6
      ctx.strokeStyle = '#EFE9E4'
      ctx.beginPath()
      ctx.moveTo(34, y)
      ctx.lineTo(W - 34, y)
      ctx.stroke()
      y += 22

      // 摘要/要点
      ctx.fillStyle = '#4E5661'
      ctx.font = '13px sans-serif'
      y = drawWrappedText(ctx, opts.summary || (ko ? '자세한 내용과 온라인 신청은 아래 QR코드를 통해 확인하세요.' : '请查收本村最新政策与办事要点，行动不便老人可由家人协助在线申报。'), 34, y, W - 68, 21, 5)

      // 元信息（地点/电话/来源）
      const metaList = (opts.meta || []).slice(0, 3)
      let metaY = Math.max(y + 10, 290)
      metaList.forEach(function (line) {
        if (metaY > 362) return
        ctx.fillStyle = '#7E8690'
        ctx.font = '11px sans-serif'
        drawWrappedText(ctx, line, 34, metaY, W - 68, 17, 1)
        metaY += 20
      })

      // 底部触达码区
      drawRoundRect(ctx, 18, 386, W - 36, 94, 14)
      ctx.fillStyle = '#FFFFFF'
      ctx.fill()
      ctx.strokeStyle = '#EAE2DC'
      ctx.lineWidth = 1
      ctx.stroke()
      drawVisualQr(ctx, 32, 398, 70, (opts.targetId || 'xinyuan') + '_' + (opts.title || ''))

      ctx.fillStyle = '#1F2329'
      ctx.font = 'bold 14px sans-serif'
      ctx.fillText(ko ? '위챗 「신원촌 정황통」 바로가기' : '转发给家人 · 一起帮爸妈办', 116, 418)
      if (opts.footerTip) {
        ctx.fillStyle = '#7E8690'
        ctx.font = '11px sans-serif'
        drawWrappedText(ctx, opts.footerTip, 116, 440, W - 144, 17, 2)
      } else {
        ctx.fillStyle = '#7E8690'
        ctx.font = '11px sans-serif'
        ctx.fillText(ko ? '이미지를 길게 눌러 위챗에 공유하세요' : '长按保存海报，发微信群或家人', 116, 440)
        ctx.fillStyle = '#555E6B'
        ctx.font = '11px sans-serif'
        ctx.fillText(ko ? '촌 당군민봉사센터：0432-64216888' : '村党群服务中心：0432-64216888', 116, 459)
      }

      wx.canvasToTempFilePath({
        canvas: canvas,
        fileType: 'png',
        quality: 1,
        success: function (fileRes) {
          resolve(fileRes.tempFilePath)
        },
        fail: function (err) {
          reject(new Error((err && err.errMsg) || '海报导出失败'))
        }
      })
    })
  })
}

/** 保存海报到系统相册（含权限引导） */
function savePosterToAlbum(filePath) {
  const ko = i18n.getLang() === 'ko'
  if (!filePath) return
  wx.saveImageToPhotosAlbum({
    filePath: filePath,
    success: function () {
      wx.showToast({
        title: ko ? '앨범에 저장되었습니다' : '已保存到相册，可直接发微信群',
        icon: 'success'
      })
    },
    fail: function (err) {
      const msg = (err && err.errMsg) || ''
      if (/cancel/i.test(msg)) return
      if (/auth deny|authorize/i.test(msg)) {
        wx.showModal({
          title: ko ? '앨범 저장 권한 필요' : '需要开启相册权限',
          content: ko ? '포스터를 저장하려면 설정에서 앨범 권한을 허용해 주세요.' : '请在设置中允许保存到相册，或长按海报图片直接保存转发。',
          confirmText: ko ? '설정 열기' : '去设置',
          confirmColor: '#B8322E',
          success: function (m) {
            if (m.confirm && wx.openSetting) wx.openSetting()
          }
        })
        return
      }
      wx.previewImage({ urls: [filePath], current: filePath })
    }
  })
}

module.exports = {
  VILLAGE_CENTER: VILLAGE_CENTER,
  chooseMapLocation: chooseMapLocation,
  openVillageLocation: openVillageLocation,
  requestProgressSubscribe: requestProgressSubscribe,
  saveSubscribeResult: saveSubscribeResult,
  generatePoster: generatePoster,
  savePosterToAlbum: savePosterToAlbum
}
