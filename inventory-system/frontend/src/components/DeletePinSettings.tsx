import { useEffect, useState } from 'react'
import { createPortal } from 'react-dom'
import type { CSSProperties } from 'react'
import { getDeletePinStatus, setDeletePin, type DeletePinStatus } from '../api'
import { showToast } from '../utils/toast'

/** 用 CSS 把字符显示成圆点（代替 type=password，避免浏览器密码管理器介入） */
const MASK = { WebkitTextSecurity: 'disc' } as CSSProperties

/**
 * 人事管理页：进出货删除共用 PIN 的设置 / 修改入口（task 2026-12-11-delete-pin）
 * - 未设置：显示黄色提示条 +「立即设置」；设置前任何人都删不了进出货
 * - 已设置：显示「修改删除 PIN」+ 上次修改人/时间
 * - 设置/修改都要输两次 4 位 PIN + 自己的登录密码；PIN 本身后端只存摘要，这里永远看不到旧 PIN
 */
export default function DeletePinSettings() {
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
      showToast(status.pinSet ? '删除 PIN 已修改，所有人的输错次数已清零' : '删除 PIN 已设置', 'success')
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
      <div style={{
        display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 12, margin: '0 0 12px',
        padding: '10px 14px', borderRadius: 8, fontSize: 14,
        background: status.pinSet ? '#f8f9fa' : '#fff4e6', border: `1px solid ${status.pinSet ? '#dee2e6' : '#ffa94d'}`
      }}>
        <span>
          <i className="fas fa-lock" style={{ marginRight: 8, color: '#e8590c' }}></i>
          {status.pinSet
            ? <>进出货删除 PIN 已设置{status.updatedBy ? `（最后由 ${status.updatedBy}${when ? ' 于 ' + when : ''} 修改）` : ''}</>
            : <b style={{ color: '#d9480f' }}>⚠ 进出货删除 PIN 尚未设置：设置前任何人都不能删除进出货记录</b>}
        </span>
        <button type="button" className="btn-generate" onClick={() => setOpen(true)} style={{ whiteSpace: 'nowrap' }}>
          {status.pinSet ? '修改删除 PIN' : '立即设置'}
        </button>
      </div>

      {open && createPortal(
        <div style={{ position: 'fixed', inset: 0, background: 'rgba(0,0,0,0.45)', zIndex: 15000, display: 'flex', alignItems: 'center', justifyContent: 'center' }}
          onMouseDown={(e) => { if (e.target === e.currentTarget) close() }}>
          <div style={{ background: '#fff', borderRadius: 12, padding: '22px 26px', width: 360, boxShadow: '0 10px 30px rgba(0,0,0,0.25)' }}
            onKeyDown={(e) => { if (e.key === 'Enter') { e.preventDefault(); save() } if (e.key === 'Escape') close() }}>
            <div style={{ fontSize: 17, fontWeight: 700, color: '#d9480f', marginBottom: 6 }}>
              {status.pinSet ? '修改删除 PIN' : '设置删除 PIN'}
            </div>
            <div style={{ fontSize: 13, color: '#555', marginBottom: 14 }}>
              全公司共用的 4 位数字，进出货删除时输入。{status.pinSet ? '修改后旧 PIN 立即失效，所有人的输错次数清零。' : ''}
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
