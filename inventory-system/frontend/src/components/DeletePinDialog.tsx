import { useEffect, useRef, useState } from 'react'
import { createPortal } from 'react-dom'
import type { CSSProperties } from 'react'
import { verifyDeletePin } from '../api'

/** 用 CSS 把字符显示成圆点（代替 type=password，避免浏览器密码管理器介入） */
const MASK = { WebkitTextSecurity: 'disc' } as CSSProperties

/**
 * 进出货删除前输入共用 PIN（task 2026-12-11-delete-pin）
 * - 4 位数字；输对 → onVerified(token)，令牌 3 分钟内可复用（批量删除只输一次）
 * - 输错由后端计次：还剩 N 次 / 满 3 次被取消删除权限 → onRevoked()
 */
export default function DeletePinDialog({ title, onVerified, onCancel, onRevoked }: {
  title: string
  onVerified: (token: string) => void
  onCancel: () => void
  onRevoked?: () => void
}) {
  const [pin, setPin] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const inputRef = useRef<HTMLInputElement>(null)

  useEffect(() => { inputRef.current?.focus() }, [])

  const submit = async () => {
    if (!/^\d{4}$/.test(pin) || busy) return
    setBusy(true)
    setError('')
    try {
      const res = await verifyDeletePin(pin)
      onVerified(res.token)
    } catch (e) {
      const msg = e instanceof Error ? e.message : 'PIN 验证失败'
      setError(msg)
      setPin('')
      if (msg.includes('已被取消') || msg.includes('没有删除权限')) {
        onRevoked?.()
      } else {
        inputRef.current?.focus()
      }
    } finally {
      setBusy(false)
    }
  }

  // 挂到 body + z-index 15000：盖住侧边栏（5000~9000），与页面其它弹窗同层
  return createPortal(
    <div style={{ position: 'fixed', inset: 0, background: 'rgba(0,0,0,0.45)', zIndex: 15000, display: 'flex', alignItems: 'center', justifyContent: 'center' }}
      onMouseDown={(e) => { if (e.target === e.currentTarget && !busy) onCancel() }}>
      <div style={{ background: '#fff', borderRadius: 12, padding: '22px 26px', width: 340, boxShadow: '0 10px 30px rgba(0,0,0,0.25)' }}>
        <div style={{ fontSize: 17, fontWeight: 700, color: '#d9480f', marginBottom: 6 }}>
          <i className="fas fa-lock" style={{ marginRight: 8 }}></i>输入删除 PIN
        </div>
        <div style={{ fontSize: 13, color: '#555', marginBottom: 14 }}>{title}</div>
        {/* 故意不用 type=password：Chrome 密码管理器会把登录用户名自动填进页面上的搜索框，表格被筛成「暂无数据」 */}
        <input ref={inputRef} type="text" name="stock-delete-pin" inputMode="numeric" autoComplete="off" data-lpignore="true" data-1p-ignore maxLength={4}
          value={pin} disabled={busy}
          onChange={(e) => { setPin(e.target.value.replace(/\D/g, '').slice(0, 4)); setError('') }}
          onKeyDown={(e) => {
            if (e.key === 'Enter') { e.preventDefault(); submit() }
            if (e.key === 'Escape' && !busy) onCancel()
          }}
          placeholder="••••"
          style={{ ...MASK, width: '100%', boxSizing: 'border-box', fontSize: 26, letterSpacing: 14, textAlign: 'center', padding: '8px 0', border: '2px solid #f99e00', borderRadius: 8 }} />
        <div style={{ minHeight: 20, fontSize: 13, color: '#c92a2a', marginTop: 8 }}>{error}</div>
        <div style={{ fontSize: 12, color: '#888', marginBottom: 14 }}>连续输错 3 次会被取消删除权限，需找人事部重新开通。</div>
        <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 10 }}>
          <button type="button" disabled={busy} onClick={onCancel}
            style={{ padding: '8px 18px', border: 'none', borderRadius: 6, background: '#6c757d', color: '#fff', cursor: 'pointer' }}>取消</button>
          <button type="button" disabled={busy || pin.length !== 4} onClick={submit}
            style={{ padding: '8px 18px', border: 'none', borderRadius: 6, background: pin.length === 4 ? '#e03131' : '#f1a1a1', color: '#fff', cursor: pin.length === 4 ? 'pointer' : 'default' }}>
            {busy ? '验证中…' : '确认删除'}
          </button>
        </div>
      </div>
    </div>,
    document.body,
  )
}
