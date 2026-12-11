import { useEffect, useState } from 'react'
import { createPortal } from 'react-dom'
import type { CSSProperties } from 'react'
import { getDeleteLock, getDeletePinStatus, setDeleteLock, setDeletePin, type DeletePinStatus } from '../api'
import { showToast } from '../utils/toast'

/** 用 CSS 把字符显示成圆点（代替 type=password，避免浏览器密码管理器介入） */
const MASK = { WebkitTextSecurity: 'disc' } as CSSProperties

// ---------- 「删除保护」卡片的统一样式（跟权限树的勾选行同字号，橙色为主色） ----------
const ORANGE = '#f76707'
const rowStyle: CSSProperties = { display: 'flex', alignItems: 'center', gap: 8, padding: '7px 10px', minHeight: 32 }
const labelStyle: CSSProperties = { color: '#495057', fontWeight: 500, whiteSpace: 'nowrap' }
const iconStyle: CSSProperties = { width: 16, textAlign: 'center', color: '#adb5bd' }
const pill = (bg: string, fg: string): CSSProperties => ({
  display: 'inline-flex', alignItems: 'center', gap: 5, padding: '1px 9px', borderRadius: 999,
  background: bg, color: fg, fontSize: '0.88em', fontWeight: 500, whiteSpace: 'nowrap',
})
const dot = (c: string): CSSProperties => ({ width: 6, height: 6, borderRadius: '50%', background: c })
const ghostBtn: CSSProperties = {
  marginLeft: 'auto', padding: '2px 12px', borderRadius: 6, border: '1px solid #dee2e6', background: '#fff',
  color: '#495057', fontSize: '0.88em', cursor: 'pointer', whiteSpace: 'nowrap',
}
const solidBtn: CSSProperties = { ...ghostBtn, border: `1px solid ${ORANGE}`, background: ORANGE, color: '#fff' }

/**
 * 删除保护卡片 · 第一行：此员工的删除锁定状态（2026-12-11 用户定稿：状态 + 明确按钮，不用勾选框，避免「取消勾选=解锁」被误会）
 * - 正常：绿色「正常」+ 白底「锁定」按钮；此人输对 PIN 就能删
 * - 已锁定：红色「已锁定」+ 橙色「解锁」按钮；连续输错 3 次由后端自动锁定
 * - 按钮都要确认，立即生效，不用按保存
 */
function LockRow({ userId }: { userId: number }) {
  const [state, setState] = useState<{ locked: boolean; failCount: number } | null>(null)
  const [busy, setBusy] = useState(false)

  useEffect(() => {
    let alive = true
    getDeleteLock(userId).then((s) => { if (alive) setState(s) }).catch(() => { if (alive) setState(null) })
    return () => { alive = false }
  }, [userId])

  if (!state) return null

  const toggle = async (locked: boolean) => {
    const ask = locked
      ? '确定锁定此员工的进出货删除？\n锁定后他点删除只会看到「已被锁定」，直到有人解锁。'
      : '确定解锁此员工的进出货删除？\n解锁后他输对共用 PIN 就能删除。'
    if (!window.confirm(ask)) return
    setBusy(true)
    try {
      await setDeleteLock(userId, locked)
      setState({ locked, failCount: locked ? 3 : 0 })
      showToast(locked ? '已锁定此人的进出货删除' : '已解锁，此人输对 PIN 即可删除', 'success')
    } catch { /* 错误提示已由 http 拦截器弹出 */ }
    setBusy(false)
  }

  const locked = state.locked
  return (
    <div style={{ ...rowStyle, background: locked ? '#fff5f5' : undefined }}
      title={locked ? '连续输错 3 次 PIN 已自动锁定；点「解锁」恢复' : '此人输对共用 PIN 就能删除进出货'}>
      <i className={'fas ' + (locked ? 'fa-lock' : 'fa-lock-open')} style={{ ...iconStyle, color: locked ? '#e03131' : '#adb5bd' }}></i>
      <span style={labelStyle}>删除</span>
      {locked
        ? <span style={pill('#ffe3e3', '#c92a2a')}><span style={dot('#e03131')} />已锁定</span>
        : <span style={pill('#e6fcf5', '#087f5b')}><span style={dot('#12b886')} />正常</span>}
      {!locked && state.failCount > 0 && <span style={{ color: '#868e96', fontSize: '0.85em' }}>已输错 {state.failCount} 次</span>}
      <button type="button" disabled={busy} onClick={() => toggle(!locked)} style={locked ? solidBtn : ghostBtn}>
        {busy ? '…' : locked ? '解锁' : '锁定'}
      </button>
    </div>
  )
}

/**
 * 权限设定「进出货」下的「删除保护」卡片（task 2026-12-11-delete-pin）：只有能管理的人看得到
 * - 第一行（有 userId 时）：此员工的删除锁定状态 + 锁定/解锁
 * - 第二行：全公司共用 PIN —— 未设置「立即设置」（设置前任何人都删不了）/ 已设置「修改」，悬停看上次修改人/时间
 * - 设置/修改都要输两次 4 位 PIN + 自己的登录密码；PIN 本身后端只存摘要，这里永远看不到旧 PIN
 */
export default function DeletePinSettings({ userId }: { userId?: number }) {
  const [status, setStatus] = useState<DeletePinStatus | null>(null)
  const [open, setOpen] = useState(false)
  const [pin1, setPin1] = useState('')
  const [pin2, setPin2] = useState('')
  const [pwd, setPwd] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')

  const load = () => { getDeletePinStatus().then(setStatus).catch(() => setStatus(null)) }
  useEffect(load, [])

  if (!status || !status.canManage) return null

  const close = () => { if (busy) return; setOpen(false); setPin1(''); setPin2(''); setPwd(''); setError('') }

  const save = async () => {
    if (!/^\d{4}$/.test(pin1)) { setError('PIN 必须是 4 位数字'); return }
    if (pin1 !== pin2) { setError('两次输入的 PIN 不一致'); return }
    if (!pwd) { setError('请输入你的登录密码确认'); return }
    setBusy(true)
    setError('')
    try {
      await setDeletePin(pin1, pwd)
      showToast(status.pinSet ? '删除 PIN 已修改，所有人的输错次数已清零、锁定已解除' : '删除 PIN 已设置', 'success')
      setBusy(false)
      close()
      load()
    } catch (e) {
      setError(e instanceof Error ? e.message : '保存失败')
      setBusy(false)
    }
  }

  const pinInput = (v: string, set: (s: string) => void, placeholder: string) => (
    // 故意不用 type=password（见 DeletePinDialog）：Chrome 会把登录用户名自动填进职员搜索框
    <input type="text" inputMode="numeric" autoComplete="off" data-lpignore="true" data-1p-ignore maxLength={4} value={v} placeholder={placeholder}
      onChange={(e) => { set(e.target.value.replace(/\D/g, '').slice(0, 4)); setError('') }}
      style={{ ...MASK, width: '100%', boxSizing: 'border-box', fontSize: 20, letterSpacing: 10, textAlign: 'center', padding: '6px 0', border: '2px solid #f99e00', borderRadius: 8, marginBottom: 10 }} />
  )

  const when = status.updatedAtMs ? new Date(Number(status.updatedAtMs)).toLocaleString() : ''

  return (
    <>
      {/* 删除保护卡片：放在权限设定「进出货」下面（2026-12-11 用户定稿，不再占职员页顶部） */}
      <div style={{ marginTop: 2, border: '1px solid #e9ecef', borderRadius: 8, background: '#fff', overflow: 'hidden', fontSize: '0.88em' }}>
        {userId != null && <LockRow userId={userId} />}
        <div style={{ ...rowStyle, borderTop: userId != null ? '1px solid #f1f3f5' : undefined }}
          title={status.pinSet && status.updatedBy ? `最后由 ${status.updatedBy}${when ? ' 于 ' + when : ''} 修改` : undefined}>
          <i className="fas fa-key" style={iconStyle}></i>
          <span style={labelStyle}>共用 PIN</span>
          {status.pinSet
            ? <span style={{ color: '#868e96', letterSpacing: 2 }}>••••</span>
            : <span style={pill('#fff4e6', '#d9480f')}><span style={dot(ORANGE)} />未设置</span>}
          <button type="button" onClick={() => setOpen(true)} style={status.pinSet ? ghostBtn : solidBtn}>
            {status.pinSet ? '修改' : '立即设置'}
          </button>
        </div>
      </div>

      {open && createPortal(
        <div style={{ position: 'fixed', inset: 0, background: 'rgba(0,0,0,0.45)', zIndex: 15000, display: 'flex', alignItems: 'center', justifyContent: 'center' }}
          // portal 里的 React 事件仍会冒泡到权限设定弹窗，这里截住
          onClick={(e) => e.stopPropagation()}
          onKeyDown={(e) => e.stopPropagation()}
          onMouseDown={(e) => { e.stopPropagation(); if (e.target === e.currentTarget) close() }}>
          <div style={{ background: '#fff', borderRadius: 12, padding: '22px 26px', width: 360, boxShadow: '0 10px 30px rgba(0,0,0,0.25)' }}
            onKeyDown={(e) => { if (e.key === 'Enter') { e.preventDefault(); save() } if (e.key === 'Escape') close() }}>
            <div style={{ fontSize: 17, fontWeight: 700, color: '#d9480f', marginBottom: 6 }}>
              {status.pinSet ? '修改删除 PIN' : '设置删除 PIN'}
            </div>
            <div style={{ fontSize: 13, color: '#555', marginBottom: 14 }}>
              全公司共用的 4 位数字，进出货删除时输入。{status.pinSet ? '修改后旧 PIN 立即失效，所有人的输错次数清零、已锁定的人全部解锁。' : ''}
            </div>
            {pinInput(pin1, setPin1, '新 PIN')}
            {pinInput(pin2, setPin2, '再输一次')}
            <input type="text" autoComplete="off" data-lpignore="true" data-1p-ignore value={pwd} placeholder="你的登录密码（确认身份）"
              onChange={(e) => { setPwd(e.target.value); setError('') }}
              style={{ ...MASK, width: '100%', boxSizing: 'border-box', fontSize: 14, padding: '9px 10px', border: '1px solid #ced4da', borderRadius: 8 }} />
            <div style={{ minHeight: 20, fontSize: 13, color: '#c92a2a', margin: '8px 0' }}>{error}</div>
            <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 10 }}>
              <button type="button" disabled={busy} onClick={close}
                style={{ padding: '8px 18px', border: 'none', borderRadius: 6, background: '#6c757d', color: '#fff', cursor: 'pointer' }}>取消</button>
              <button type="button" disabled={busy} onClick={save}
                style={{ padding: '8px 18px', border: 'none', borderRadius: 6, background: '#20c997', color: '#fff', cursor: 'pointer' }}>
                {busy ? '保存中…' : '保存'}
              </button>
            </div>
          </div>
        </div>,
        document.body,
      )}
    </>
  )
}
