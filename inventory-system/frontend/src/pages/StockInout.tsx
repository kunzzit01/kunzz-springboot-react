import { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { createPortal } from 'react-dom'
import { useBlocker, useNavigate } from 'react-router-dom'
import { createStockInout, checkStockInout, deleteStockInout, exportBranchExcel, getCodeNumbers, getInvoiceData, getMe, getPriceBatches, getPriceStock, getProductDefaultPrice, getProducts,
  getRemarkCodes, getRemarkCodeOptions, getShippers, getStaff, getStockInout, getStockPerms, restoreStockInout, updateStockInout, type CheckInoutResult } from '../api'
import { useRowHighlight } from '../utils/rowHighlight'
import { generateInvoiceNumber, generateInvoicePdf } from '../utils/invoicePdf'
import { useRealtime } from '../utils/useRealtime'
import type { StockInout } from '../types'
import '../styles/stockinout.css'
import ModalClose from '../components/ModalClose'
import DateField from '../components/DateField'
import SelectField from '../components/SelectField'
import AiAssistant from '../components/AiAssistant'
import { showToast } from '../utils/toast'
import SaveGuardDialog from '../components/SaveGuardDialog'
import DeletePinDialog from '../components/DeletePinDialog'

/** 进出货管理：完整对齐 stockeditall.php（unified-header-row + 日历 + 行内新增 + HIFO + 批量操作 + 导出弹窗） */
const SYSTEMS = [
  { key: 'central', label: '中央' },
  { key: 'j1', label: 'J1' },
  { key: 'j2', label: 'J2' },
  { key: 'j3', label: 'J3' },
]
const VIEW_NAMES: Record<string, string> = { list: '总库存', records: '进出货', remark: '货品备注', product: '货品种类', sot: '货品异常' }
const SPEC_OPTIONS = ['Tub', 'Kilo', 'Piece', 'Bottle', 'Box', 'Packet', 'Carton', 'Tin', 'Roll', 'Nos', 'mL', 'Glass']
const TYPE_OPTIONS = ['Service Line', 'Sake', 'Kitchen', 'Sushi Bar']
const PAGE_SIZE = 20000 // 对齐旧系统：一次性加载日期范围内全部记录（虚拟滚动渲染）
const MONTHS = ['1月', '2月', '3月', '4月', '5月', '6月', '7月', '8月', '9月', '10月', '11月', '12月']

const fmtNum = (v: any) => {
  const n = parseFloat(String(v ?? ''))
  if (isNaN(n) || n === 0) return '0.000'
  return n.toFixed(3)
}
const fmtMoney = (v: any) => {
  const n = parseFloat(String(v ?? ''))
  if (isNaN(n)) return '0.00'
  return n.toFixed(2)
}

// 渲染价格：显示 2 位小数，若原始单价（数据库精度）与显示价有差异则标记悬浮（8/23 线上修复）
const renderPriceRawTip = (rawVal: any) => {
  const raw = parseFloat(String(rawVal ?? ''))
  if (isNaN(raw)) return fmtMoney(rawVal || 0)
  const dispStr = fmtMoney(raw)
  const rounded = Math.round(raw * 100) / 100
  if (Math.abs(raw - rounded) < 0.0001) return dispStr
  const rawStr = String(parseFloat(raw.toFixed(6)))
  return <span className="raw-price-hover" data-raw-price={rawStr}>{dispStr}</span>
}

// 悬浮提示：fixed 定位到 body，避免被表格滚动容器 overflow 裁剪或与表头 z-index 冲突（8/23 线上修复）
function useRawPriceTooltip() {
  useEffect(() => {
    const onOver = (e: MouseEvent) => {
      const t = e.target as HTMLElement
      const el = t && t.closest ? t.closest('.raw-price-hover') : null
      if (!el) return
      const raw = el.getAttribute('data-raw-price')
      if (!raw) return
      let tip = document.getElementById('raw-price-tooltip') as HTMLElement | null
      if (!tip) {
        tip = document.createElement('div')
        tip.id = 'raw-price-tooltip'
        tip.className = 'raw-price-pop-fixed'
        document.body.appendChild(tip)
      }
      tip.textContent = 'RM ' + raw
      tip.style.display = 'block'
      const r = el.getBoundingClientRect()
      const tipW = tip.offsetWidth
      const tipH = tip.offsetHeight
      let left = r.left + r.width / 2 - tipW / 2
      left = Math.max(4, Math.min(left, window.innerWidth - tipW - 4))
      tip.style.left = left + 'px'
      if (r.top - tipH - 8 >= 0) {
        tip.style.top = (r.top - tipH - 8) + 'px'
      } else {
        tip.style.top = (r.bottom + 8) + 'px'
      }
    }
    const onOut = (e: MouseEvent) => {
      const t = e.target as HTMLElement
      if (t && t.closest && t.closest('.raw-price-hover')) {
        const tip = document.getElementById('raw-price-tooltip')
        if (tip) tip.style.display = 'none'
      }
    }
    document.addEventListener('mouseover', onOver)
    document.addEventListener('mouseout', onOut)
    return () => {
      document.removeEventListener('mouseover', onOver)
      document.removeEventListener('mouseout', onOut)
      document.getElementById('raw-price-tooltip')?.remove()
    }
  }, [])
}

const fmtDate = (d: Date) => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`

/** 自动补全下拉（对齐线上 combobox）
 *  下拉菜单通过 portal 渲染到 body 并 fixed 定位，避免被表格滚动容器 overflow 裁剪；
 *  输入框底部空间不足时自动向上展开（对齐旧系统 calculateDropdownPosition）。 */
type ComboOption = string | { label: string; value: string }

function Combobox({ options, value, onChange, onSelect, placeholder, style, disabled, className }: {
  options: ComboOption[]
  value: string
  onChange: (v: string) => void
  onSelect?: (v: string, opt?: { label: string; value: string }) => void
  placeholder?: string
  style?: React.CSSProperties
  disabled?: boolean
  /** 包裹层附加类名（货品选择栏传 product-combo：单独给一套醒目边框，见 stockinout.css） */
  className?: string
}) {
  const [open, setOpen] = useState(false)
  const [focusAll, setFocusAll] = useState(false)
  const [pos, setPos] = useState<{ top?: number; bottom?: number; left: number; width: number; up: boolean; maxH: number } | null>(null)
  const ref = useRef<HTMLDivElement>(null)
  const dropRef = useRef<HTMLDivElement>(null)
  // 选项归一化：纯字符串或 { label, value }（货品显示 NAME (SUPPLIER)、编号显示 CODE (NAME)，对齐旧系统）
  const norm = useMemo(
    () => options.map(o => (typeof o === 'string' ? { label: o, value: o } : o)),
    [options],
  )
  const filtered = useMemo(
    // 对齐旧系统：展示全部匹配项（可滚动），不做条数截断；按 value（真实值）过滤
    () => norm.filter(o => !(focusAll ? '' : value) || o.value.toLowerCase().includes((focusAll ? '' : value).toLowerCase())),
    [norm, value, focusAll],
  )
  const close = () => setOpen(false)
  // 计算下拉位置：基于输入框 viewport 坐标（fixed 定位），下方空间不足（约 280px）时向上展开。
  // 向上展开用 bottom 定位（选单底部贴住输入框顶部，按实际高度自然贴合，无估算缝隙）
  const computePos = (): { top?: number; bottom?: number; left: number; width: number; up: boolean; maxH: number } | null => {
    const input = ref.current?.querySelector('input')
    if (!input) return null
    const r = input.getBoundingClientRect()
    const DROP_H = 280
    const below = window.innerHeight - r.bottom - 8
    const above = r.top - 8
    let up: boolean
    if (below >= DROP_H) up = false
    else if (above >= DROP_H) up = true
    else up = above > below
    // 宽度按最长选项内容自适应（对齐旧系统 min-width 200 / max-width 400；本版放大到 240/460 更好读），选项不换行
    const canvas = document.createElement('canvas')
    const ctx = canvas.getContext('2d')
    let w = Math.max(r.width, 240)
    if (ctx) {
      // 与选项字体一致（16px）
      ctx.font = '16px -apple-system, BlinkMacSystemFont, Segoe UI, Roboto, sans-serif'
      for (const o of filtered) w = Math.max(w, ctx.measureText(o.label).width + 44)
    }
    const width = Math.min(460, w)
    // 靠右的输入框（收货单位等）：左缘夹紧，避免选单溢出视口右边
    const left = Math.max(4, Math.min(r.left, window.innerWidth - width - 8))
    // 向上时按可用空间限高避免超出视口顶
    if (up) return { bottom: window.innerHeight - r.top + 4, left, width, up, maxH: Math.min(280, Math.max(80, above)) }
    return { top: r.bottom + 2, left, width, up, maxH: 280 }
  }
  const openDropdown = () => { setPos(computePos()); setOpen(true) }
  useEffect(() => {
    const h = (e: MouseEvent) => {
      const t = e.target as Node
      // 点击输入框包裹层或 portal 下拉内都不关闭
      if (ref.current?.contains(t) || dropRef.current?.contains(t)) return
      setOpen(false)
    }
    document.addEventListener('click', h)
    return () => document.removeEventListener('click', h)
  }, [])
  // 打开期间滚动 → 跟随输入框重新定位（不关闭，避免选单被滚动误关）
  useEffect(() => {
    if (!open) return
    const h = () => setPos(computePos())
    window.addEventListener('scroll', h, true)
    const sc = ref.current?.closest('.table-scroll-container') as HTMLElement | null
    sc?.addEventListener('scroll', h)
    return () => {
      window.removeEventListener('scroll', h, true)
      sc?.removeEventListener('scroll', h)
    }
  }, [open])
  return (
    <div ref={ref} className={className} style={{ position: 'relative', flex: 1, minWidth: 80, ...style }}>
      <input className="table-input text-input" placeholder={placeholder} value={value} disabled={disabled}
        style={{ width: '100%', paddingRight: value && !disabled ? 22 : 8 }}
        onChange={(e) => { setFocusAll(false); onChange(e.target.value); openDropdown() }}
        onFocus={(e) => { e.target.select(); setFocusAll(false); openDropdown() }} />
      {/* 清除按钮：点击后清空当前值（方便更换货品/编号） */}
      {value && !disabled && (
        <button type="button"
          onClick={(e) => { e.stopPropagation(); onChange(''); openDropdown() }}
          style={{ position: 'absolute', right: 4, top: '50%', transform: 'translateY(-50%)', background: 'none', border: 'none', color: '#b98a3a', cursor: 'pointer', fontSize: 16, lineHeight: 1, padding: '2px 4px', zIndex: 2, borderRadius: 4 }}
          title="清除">×</button>
      )}
      {/* 选单样式内联：浮层 portal 到 body，不在 .sio-root 作用域内（class 选择器命中不到）；
          sio-combo-panel 只用于滚动条（伪元素没法内联），规则在 stockinout.css 无前缀区 */}
      {open && !disabled && pos && createPortal(
        <div ref={dropRef} className="sio-combo-panel" style={{
          position: 'fixed', left: pos.left, width: pos.width, zIndex: 9999,
          top: pos.top ?? 'auto', bottom: pos.bottom ?? 'auto',
          background: '#fff', border: '2px solid #f99e00', borderRadius: 10,
          boxShadow: '0 10px 28px rgba(88,62,4,.18), 0 2px 6px rgba(88,62,4,.10)',
          padding: 6, maxHeight: pos.maxH, overflow: 'auto', overscrollBehavior: 'contain',
          textAlign: 'left', animation: 'sioComboPop .12s ease-out',
        }}>
          {filtered.length === 0 && <div style={{ padding: '14px', color: '#9ca3af', fontSize: 15, textAlign: 'center' }}>无匹配</div>}
          {filtered.map((o, i) => {
            // 两段式：主体深色 + 尾部括号（供应商/编号）浅灰，长清单更好扫读
            const m = o.label.match(/^(.*\S)\s*(\([^()]*\))\s*$/)
            const main = m ? m[1] : o.label
            const tail = m ? m[2] : ''
            return (
              <div key={o.value + '-' + i} onClick={() => { setFocusAll(false); onChange(o.value); onSelect?.(o.value, o); close() }}
                className="sio-combo-item"
                style={{
                  display: 'flex', alignItems: 'baseline', gap: 6,
                  padding: '10px 14px', borderRadius: 8, cursor: 'pointer', fontSize: 16, lineHeight: 1.35,
                  borderTop: i > 0 ? '1px solid #f1ece2' : 'none', // 浅分割线
                  transition: 'background .12s ease, box-shadow .12s ease',
                }}
                title={o.label}
                onMouseEnter={e => { e.currentTarget.style.background = '#fff4e0'; e.currentTarget.style.boxShadow = 'inset 3px 0 0 #f99e00' }}
                onMouseLeave={e => { e.currentTarget.style.background = 'transparent'; e.currentTarget.style.boxShadow = 'none' }}>
                <span style={{ color: '#111827', fontWeight: 500, minWidth: 0, overflow: 'hidden', whiteSpace: 'nowrap', textOverflow: 'ellipsis' }}>{main}</span>
                {tail && <span style={{ color: '#9ca3af', fontSize: 14, flex: '0 0 auto' }}>{tail}</span>}
              </div>
            )
          })}
        </div>,
        document.body,
      )}
    </div>
  )
}

interface NewRow {
  key: string
  date: string
  codeNumber: string
  productName: string
  inQty: string
  outQty: string
  target: string
  specification: string
  price: string
  priceMode: string
  type: string
  remarkChecked: boolean
  remarkPrefix: string
  remarkSuffix: string
  receiver: string
  remark: string
  hifoBase?: string
  /** HIFO 提示：这次出货跨几个价格层（>1 才显示拆行按钮） */
  hifoTiers?: number
  /** 拆行时用的出货总量（按钮文案用） */
  hifoSplitQty?: string
  /** 货品供应商（选货品时记录，明确进货时自动填入并锁死） */
  supplier?: string
  /** 该行自己的价格/库存选项（各新增行独立，避免互相覆盖） */
  stockOptions?: { price: string; available_stock: number }[]
}

const QUICK_RANGES: Record<string, [Date, Date]> = {
  today: [new Date(), new Date()],
  yesterday: [new Date(Date.now() - 864e5), new Date(Date.now() - 864e5)],
  thisWeek: [(() => { const d = new Date(); return new Date(d.getFullYear(), d.getMonth(), d.getDate() - ((d.getDay() + 6) % 7)) })(), new Date()],
  lastWeek: [(() => { const d = new Date(); return new Date(d.getFullYear(), d.getMonth(), d.getDate() - ((d.getDay() + 6) % 7) - 7) })(), (() => { const d = new Date(); return new Date(d.getFullYear(), d.getMonth(), d.getDate() - ((d.getDay() + 6) % 7) - 1) })()],
  thisMonth: [(() => { const d = new Date(); return new Date(d.getFullYear(), d.getMonth(), 1) })(), new Date()],
  lastMonth: [(() => { const d = new Date(); return new Date(d.getFullYear(), d.getMonth() - 1, 1) })(), (() => { const d = new Date(); return new Date(d.getFullYear(), d.getMonth(), 0) })()],
  thisYear: [(() => { const d = new Date(); return new Date(d.getFullYear(), 0, 1) })(), new Date()],
  lastYear: [(() => { const d = new Date(); return new Date(d.getFullYear() - 1, 0, 1) })(), (() => { const d = new Date(); return new Date(d.getFullYear() - 1, 11, 31) })()],
}
const QUICK_KEYS = ['today', 'yesterday', 'thisWeek', 'lastWeek', 'thisMonth', 'lastMonth', 'thisYear', 'lastYear', 'allTime']
const QUICK_LABELS = ['今天', '昨天', '本周', '上周', '这个月', '上个月', '今年', '去年', '全时段']

export default function StockInout() {
  useRawPriceTooltip()
  // 从 URL 读取初始系统（对齐 ?system=j3）
  const urlSystem = new URL(window.location.href).searchParams.get('system')
  const [system, setSystem] = useState(urlSystem && SYSTEMS.some(s => s.key === urlSystem) ? urlSystem : 'central')
  // 页面权限（职员管理·权限设定→库存→系统选项）：null = 未配置（默认全部可用）；[] = 全部关闭（锁定）
  const [allowedSystems, setAllowedSystems] = useState<string[] | null>(null)
  const [viewOpen, setViewOpen] = useState(false)
  const [sysOpen, setSysOpen] = useState(false)
  const [rows, setRows] = useState<StockInout[]>([])
  // 新增保存后定位高亮（按 id）
  const { flash, isHl } = useRowHighlight((r: any) => String(r.id))
  const [total, setTotal] = useState(0)
  const [page, setPage] = useState(0)
  const [kw, setKw] = useState('') // 输入框即时值
  const [searchKw, setSearchKw] = useState('') // 防抖后的搜索词（300ms，对齐旧系统 setupRealTimeSearch）
  const [exactMatch, setExactMatch] = useState(false) // 精确搜索：产品名 = 关键字（不区分大小写）
  const searchTimer = useRef<ReturnType<typeof setTimeout> | null>(null)
  // 默认日期范围 = 今天（对齐线上：默认加载今日记录）
  const [dateRange, setDateRange] = useState({ start: fmtDate(new Date()), end: fmtDate(new Date()) })
  // 全时段搜索（2026-10-27）：开启后忽略日期范围，只按关键字搜全部历史
  const [allTime, setAllTime] = useState(false)
  // 多行编辑：同时可编辑多行，每行独立的草稿与价格选项（互不覆盖）
  const [editingIds, setEditingIds] = useState<Set<number>>(new Set())
  const [editDrafts, setEditDrafts] = useState<Record<number, Record<string, string>>>({})
  const [editPriceOptions, setEditPriceOptions] = useState<Record<number, { price: string; available_stock: number }[]>>({})
  const [batchMode, setBatchMode] = useState(false)
  const [selected, setSelected] = useState<Set<number>>(new Set())
  // 进出货检查弹窗（8/24 新增：Search Bar + 日期 + IN/OUT 总额）
  const [checkOpen, setCheckOpen] = useState(false)
  const [checkForm, setCheckForm] = useState({ name: '', start: fmtDate(new Date()), end: fmtDate(new Date()) })
  const [checkResult, setCheckResult] = useState<CheckInoutResult | null>(null)
  const [checkLoading, setCheckLoading] = useState(false)
  const [newRows, setNewRows] = useState<NewRow[]>([])
  // 弹窗
  const [calOpen, setCalOpen] = useState(false)
  const [quickOpen, setQuickOpen] = useState(false)
  const [quickLabel, setQuickLabel] = useState('')
  const [rowsModal, setRowsModal] = useState(false)
  const [rowsForm, setRowsForm] = useState({ date: fmtDate(new Date()), count: '1', remark: '' })
  const [exportOpen, setExportOpen] = useState(false)
  const [exportForm, setExportForm] = useState({ start: '', end: '', system: '', invoiceDate: '', invoiceSuffix: '', includeIn: true, includeOut: true })
  // 保存中标志（防连点/防重复提交，对齐旧系统 batchSaveNewRows 的 disabled + spinner）
  const [saving, setSaving] = useState(false)
  const savingRef = useRef(false)   // state 异步：双击 / Ctrl+S 连按能穿过去
  const [askOpen, setAskOpen] = useState(false)
  // 进货备注拦截高亮：这些行未勾选「货品备注」，但货品在货品备注里还有编号在库（task 2026-11-03-inout-remark-required）
  const [remarkHintKeys, setRemarkHintKeys] = useState<string[]>([])
  // 删除撤销（对齐旧系统 undoDelete：删除后 10 秒内可撤销，Ctrl+Shift+Z）
  const [undo, setUndo] = useState<{ ids: number[]; count: number } | null>(null)
  const undoTimer = useRef<number | null>(null)
  // 删除需共用 PIN（task 2026-12-11-delete-pin）；连续输错 3 次被锁定后 canDelete=false
  const [canDelete, setCanDelete] = useState(true)
  const [pinAsk, setPinAsk] = useState<{ title: string; run: (token: string) => Promise<void> } | null>(null)
  const [showTop, setShowTop] = useState(false)
  // 搜索框默认收起（2026-10-29 用户定稿：刷新后保持收起，需要时自己点开）
  const [searchExpanded, setSearchExpanded] = useState(false)
  const searchInputRef = useRef<HTMLInputElement>(null)
  const navigate = useNavigate()

  const [productOptions, setProductOptions] = useState<{ label: string; value: string }[]>([])
  const [codeOptions, setCodeOptions] = useState<{ label: string; value: string }[]>([])
  const [shipperOptions, setShipperOptions] = useState<string[]>([])
  // 备注编号选择器：某行「有哪些编号可选 + 各剩多少」（按 货品|行键 缓存，出货时点开才拉）
  const [remarkPickFor, setRemarkPickFor] = useState<string | null>(null)
  const [remarkPickOpts, setRemarkPickOpts] = useState<{ remark_number: string; available: number; specification?: string }[]>([])
  const [remarkPickLoading, setRemarkPickLoading] = useState(false)
  // 浮层坐标（td 有 overflow:hidden，必须 portal 到 body + fixed 定位，否则被裁掉）
  const [remarkPickPos, setRemarkPickPos] = useState<{ top?: number; bottom?: number; left: number; minWidth: number; maxHeight: number } | null>(null)
  // 一次选择只回填一次（同时挂了 mousedown / click 两条路，避免浏览器差异导致漏填或重复填）
  const remarkPickFiredRef = useRef(false)
  // 创建人昵称映射（对齐旧系统 resolveCreatedByNicknames：nickname > username_cn > username）
  const [nicknameMap, setNicknameMap] = useState<Map<string, string>>(new Map())
  const [currentUser, setCurrentUser] = useState('')
  const newRowCounter = useRef(0)
  // 最新新增行快照：事件闭包里的 newRows 可能滞后（先填数量、后选货品时读不到刚填的值）
  const newRowsRef = useRef<NewRow[]>([])
  newRowsRef.current = newRows
  // 虚拟滚动（对齐 VIRTUAL_SCROLL_THRESHOLD=80）
  const scrollRef = useRef<HTMLDivElement>(null)
  const tableRef = useRef<HTMLTableElement>(null)
  const [scrollTop, setScrollTop] = useState(0)
  const ROW_HEIGHT = 37
  const VIRTUAL_THRESHOLD = 80
  // 日历状态
  const [calYear, setCalYear] = useState(new Date().getFullYear())
  const [calMonth, setCalMonth] = useState(new Date().getMonth())
  const [calStart, setCalStart] = useState<Date | null>(null)
  const [calEnd, setCalEnd] = useState<Date | null>(null)
  const [calPreview, setCalPreview] = useState<Date | null>(null)

  // duration 可选：拦截类通知需要停留久一点，让用户看清要求（task 2026-11-03-inout-remark-required）
  const showMsg = (msg: string, type = 'success', duration?: number) => showToast(msg, type, duration)
  // 权限锁定：配置过权限树且系统选项全空 → 整页锁定（数据区隐藏，仅显示提示）
  const locked = allowedSystems !== null && allowedSystems.length === 0

  // 实时搜索（对齐旧系统 setupRealTimeSearch：300ms 防抖 + 搜索后回到第一页）
  const onSearchInput = (v: string) => {
    setKw(v)
    if (searchTimer.current) clearTimeout(searchTimer.current)
    searchTimer.current = setTimeout(() => {
      setSearchKw(v)
      setPage(0)
    }, 300)
  }

  const load = (p: number) =>
    getStockInout({
      page: p, size: PAGE_SIZE,
      targetSystem: system === 'central' ? undefined : system,
      keyword: searchKw || undefined,
      exactMatch: exactMatch || undefined,
      // 全时段：不传日期 = 后端不加日期条件
      startDate: allTime ? undefined : (dateRange.start || undefined),
      endDate: allTime ? undefined : (dateRange.end || undefined),
    })
      .then((res) => { setRows(res.items); setTotal(res.total); return res.items })
      .catch(() => [] as StockInout[])
  useEffect(() => { load(page) }, [page, system, searchKw, exactMatch, dateRange.start, dateRange.end, allTime]) // eslint-disable-line react-hooks/exhaustive-deps

  // 全站实时更新：收到当前系统变更信号自动刷新（节流 3s + 尾部补刷；编辑行/弹窗打开时暂停）
  useRealtime(system, () => load(page), 1000, 3000, () =>
    editingIds.size > 0 || viewOpen || checkOpen || rowsModal || exportOpen || sysOpen)

  useEffect(() => {
    // 货品下拉：显示 NAME (SUPPLIER)，无供应商回退 NAME (CODE)（对齐旧系统 generateComboboxOptions）
    getProducts(system).then((list) => setProductOptions((list || []).map((p: any) => {
      const name = String(p?.product_name || '')
      const sup = String(p?.supplier || '').trim()
      const code = String(p?.product_code || '').trim()
      // code 随选项带出：同名多供应商时据此定位所点的那一条（仅内部用，显示不变）
      return { value: name, label: sup ? `${name} (${sup})` : code ? `${name} (${code})` : name, code }
    }))).catch(() => {})
    // 编号下拉：显示 CODE (NAME)（对齐旧系统）
    getCodeNumbers(system).then((list) => setCodeOptions((list || []).map((c: any) => {
      const code = String(c?.code_number || '')
      const name = String(c?.product_name || '').trim()
      return { value: code, label: name ? `${code} (${name})` : code }
    }))).catch(() => {})
    getShippers().then((list) => setShipperOptions(list || [])).catch(() => {})
    // 当前登录用户（用于 created_by / deleted_by，对齐旧系统存 username）
    getMe().then((u) => setCurrentUser(u?.username || '')).catch(() => {})
    // 页面权限（对齐旧 check_permissions.php：无记录 = 默认全部可用；记录全空 = 明确关闭）
    getStockPerms().then((p: any) => {
      // 进出货删除人人可用（输对 PIN），只有被锁定（连续输错 3 次）时 canDelete=false
      setCanDelete(p?.canDelete !== false)
      const configured = p == null ? false : (p.configured ?? ((p.systems || []).length > 0 || (p.views || []).length > 0))
      if (!configured) return
      const allowed = (p.systems || []).map((s: string) => s.toLowerCase())
      setAllowedSystems(allowed)
      setSystem(prev => {
        if (allowed.includes(prev)) return prev
        const first = SYSTEMS.map(s => s.key).filter(k => allowed.includes(k))[0]
        if (first) {
          const base = window.location.pathname.split('?')[0]
          window.history.replaceState(null, '', first === 'central' ? base : base + '?system=' + first)
        }
        return first || prev
      })
    }).catch(() => {})
    // 用户名 → 昵称映射（创建人列展示昵称，对齐旧系统 stockeditapi.php resolveCreatedByNicknames）
    getStaff().then((list) => {
      const m = new Map<string, string>()
      ;(list || []).forEach((u: any) => {
        if (u?.username) m.set(u.username, u.displayName || u.nickname || u.usernameCn || u.username)
      })
      setNicknameMap(m)
    }).catch(() => {})
    const h = () => setShowTop(window.scrollY > 150)
    window.addEventListener('scroll', h)
    // smartSearch：点击外部且输入为空时折叠（对齐 collapseSmartSearch）
    const outClick = (e: MouseEvent) => {
      const t = e.target as HTMLElement
      // 点击日历弹窗或日期选择器外部时关闭日历
      const calPopup = document.querySelector('.sio-root .calendar-popup')
      if (calPopup && !t.closest('.calendar-popup') && !t.closest('.date-range-picker')) setCalOpen(false)
      // 点击快速选择（时段）菜单外部时关闭
      const qd = document.querySelector('.sio-root .quick-dropdown')
      if (qd && !t.closest('.quick-dropdown')) setQuickOpen(false)
      // 点击备注编号选择器外部时关闭（点编号框本身不关：它自己负责开/关，否则会被这次 click 立刻关掉）
      if (!t.closest('.remark-pick') && !t.closest('.remark-pick-btn') && !t.closest('.remark-code-input')) setRemarkPickFor(null)
      const w = document.querySelector('.sio-root .header-search .smartSearchWrapper')
      if (w && w.contains(t)) return
      // 点外部：输入框没内容就收起（用户 2026-10-29：“收不了” —— 必须能收）
      if (!searchInputRef.current?.value) setSearchExpanded(false)
    }
    document.addEventListener('click', outClick)
    return () => {
      window.removeEventListener('scroll', h)
      document.removeEventListener('click', outClick)
    }
  }, [])

  // ---- 快捷键（对齐旧系统 stockeditall.js 全局快捷键：Ctrl+S 保存当前行、Ctrl+Shift+S 批量保存、Ctrl+Shift+Z 撤销、Ctrl+D 批量删除、Ctrl+A 加行、Ctrl+Shift+A 新增弹窗） ----
  const shortcutRef = useRef<(e: KeyboardEvent) => void>(() => {})
  useEffect(() => {
    shortcutRef.current = (e: KeyboardEvent) => {
      const active = document.activeElement as HTMLElement | null
      const isInput = !!active && (active.tagName === 'INPUT' || active.tagName === 'TEXTAREA' || active.tagName === 'SELECT' || active.isContentEditable)
      // 弹窗/日历内不抢快捷键（对齐旧系统 isShortcutBlockedInput）
      const inBlocked = !!active?.closest('.modal-overlay, .calendar-popup, .sio-undo-bar')
      const inTable = !!active?.closest('.stock-table tbody')
      if (!(e.ctrlKey || e.metaKey)) return
      if (pinAsk) return // PIN 弹窗打开时不响应快捷键
      // A. 撤销删除 (Ctrl+Shift+Z)
      if (e.shiftKey && (e.code === 'KeyZ' || e.key === 'z' || e.key === 'Z')) {
        e.preventDefault(); e.stopPropagation()
        undoDelete(); return
      }
      // A2. 批量删除 (Ctrl+D)：未开启→进入批量模式；已开启→确认删除
      if (!e.shiftKey && (e.code === 'KeyD' || e.key === 'd' || e.key === 'D')) {
        e.preventDefault()
        if (batchMode) confirmBatchDelete(); else toggleBatch() // 两者都会先检查是否被锁定并提示
        return
      }
      // A3. 打开新增记录弹窗 (Ctrl+Shift+A)
      if (e.shiftKey && (e.code === 'KeyA' || e.key === 'a' || e.key === 'A')) {
        if (!isInput) { e.preventDefault(); showDateRowsModal() }
        return
      }
      // A4. 新增一行 (Ctrl+A)：表格内可连续按，不抢焦点
      if (!e.shiftKey && (e.code === 'KeyA' || e.key === 'a' || e.key === 'A')) {
        if (!inBlocked && (!isInput || inTable)) {
          e.preventDefault(); e.stopPropagation()
          appendNewRow()
        }
        return
      }
      // B. 批量保存 (Ctrl+Shift+S)：有编辑中行→逐行保存全部；否则保存全部待存新增行
      if (e.shiftKey && (e.code === 'KeyS' || e.key === 's' || e.key === 'S')) {
        e.preventDefault()
        if (editingIds.size > 0) { saveAllEdits(); return }
        if (newRows.length > 0) saveNewRows()
        return
      }
      // B2. 保存 (Ctrl+S)：从上往下存**第一条**待存行，不用先点光标。
      // 渲染顺序：已有记录（含编辑中的）在上，新增行在下 —— 所以先看编辑中的，没有就存第一条新增行。
      // 连按 Ctrl+S 即一条一条往下存（存掉的那条会离开待存列表）。
      if (e.code === 'KeyS' || e.key === 's' || e.key === 'S') {
        e.preventDefault()
        const firstEditing = rows.find(r => editingIds.has(Number(r.id)))
        if (firstEditing) { saveEdit(Number(firstEditing.id)); return }
        if (newRows.length > 0) { saveNewRows([newRows[0].key]); return }
        showMsg('没有需要保存的记录', 'info')
        return
      }
    }
  })
  useEffect(() => {
    const h = (e: KeyboardEvent) => { if (e.ctrlKey || e.metaKey) shortcutRef.current(e) }
    window.addEventListener('keydown', h, true)
    return () => window.removeEventListener('keydown', h, true)
  }, [])

  const fmtCN = (d: string) => {
    const [y, m, dd] = d.split('-')
    return `${y}年${m}月${dd}日`
  }
  const fmtDayAbbr = (d?: string) => {
    if (!d) return '-'
    const dt = new Date(d + 'T00:00:00')
    const MON = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec']
    return `${dt.getDate()} ${MON[dt.getMonth()]}`
  }
  const useVirtual = rows.length > VIRTUAL_THRESHOLD && newRows.length === 0
  // ---- 变高行虚拟滚动（自然换行 + DOM 实测校正）：货品名过长自动换行，不截断不裁剪 ----
  // 行高先用 canvas 估算做种子（贴近真实），渲染后用真实 DOM 高度校正 → 虚拟画布与实际一致；
  // 行高参数与 stockinout.css 的 clamp() 一致（line-height/padding/font-size 随视口缩放）
  const [viewportW, setViewportW] = useState(() => window.innerWidth)
  const [tableW, setTableW] = useState(1200)
  const rowMetrics = useMemo(() => ({
    lineH: Math.min(24, Math.max(14, viewportW * 0.0125)),  // td span line-height clamp(14px, 1.25vw, 24px)
    padV: Math.min(8, Math.max(4, viewportW * 0.0042)),     // span 纵向 padding clamp(4px, 0.42vw, 8px)
    padH: Math.min(12, Math.max(6, viewportW * 0.0063)),    // span 横向 padding clamp(6px, 0.63vw, 12px)
    font: Math.min(14, Math.max(8, viewportW * 0.0074)),    // td 字号 clamp(8px, 0.74vw, 14px)
  }), [viewportW])
  const measureCanvasRef = useRef<CanvasRenderingContext2D | null>(null)
  useEffect(() => {
    const onResize = () => { setViewportW(window.innerWidth); setTableW(scrollRef.current?.clientWidth || 1200) }
    window.addEventListener('resize', onResize)
    return () => window.removeEventListener('resize', onResize)
  }, [])
  useEffect(() => { setTableW(scrollRef.current?.clientWidth || 1200) }, [rows.length, useVirtual])
  // 估算货品名换行行数（近似 CSS word-break/overflow-wrap：无空格逐字断行，有空格按词断，超长词再按字断）
  const measureLines = (text: string, usable: number, font: number) => {
    if (!text) return 1
    if (!measureCanvasRef.current) measureCanvasRef.current = document.createElement('canvas').getContext('2d')
    const ctx = measureCanvasRef.current
    if (!ctx) return 1
    ctx.font = `400 ${font}px -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, 'Noto Sans SC', 'Microsoft YaHei', sans-serif`
    const w = (s: string) => ctx.measureText(s).width
    if (!text.includes(' ')) return Math.max(1, Math.ceil(w(text) / usable))
    let lines = 1, cur = 0
    for (const word of text.split(' ')) {
      const ww = w(word)
      if (ww > usable) {
        if (cur > 0) { lines++; cur = 0 }
        const n = Math.ceil(ww / usable)
        lines += n - 1
        cur = ww - (n - 1) * usable
        continue
      }
      if (cur > 0 && cur + w(' ') + ww > usable) { lines++; cur = ww }
      else cur = cur === 0 ? ww : cur + w(' ') + ww
    }
    return Math.max(1, lines)
  }
  // 每行高度（0=未知→按单行默认）；种子=canvas 估算，渲染后实测校正
  const [rowH, setRowH] = useState<number[]>([])
  useEffect(() => {
    if (!useVirtual) { setRowH([]); return }
    const { lineH, padV, padH, font } = rowMetrics
    // 名称列宽 11%（colgroup col 定义）；×0.97 防测量误差导致少算行数
    const usable = Math.max(40, tableW * 0.11 - padH * 2 - 2) * 0.97
    const arr: number[] = []
    for (const r of rows) {
      const lines = measureLines(String(r.productName || ''), usable, font)
      arr.push(padV * 2 + lines * lineH)
    }
    setRowH(arr)
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [rows, useVirtual, tableW, rowMetrics])
  const defaultRowH = rowMetrics.padV * 2 + rowMetrics.lineH
  const rowPrefix = useMemo(() => {
    const prefix: number[] = [0]
    let acc = 0
    for (let i = 0; i < rows.length; i++) {
      const h = rowH[i] && rowH[i]! > 0 ? rowH[i]! : defaultRowH
      acc += h
      prefix.push(acc)
    }
    return { prefix, total: acc }
  }, [rows.length, rowH, defaultRowH])
  const rowPrefixRef = useRef(rowPrefix)
  useEffect(() => { rowPrefixRef.current = rowPrefix }, [rowPrefix])
  // 渲染后实测可见行真实高度，校正种子估算偏差（估算误差只会触发一次重算，不裁剪内容）
  // 依赖必须显式：早先没有依赖数组 → 每次渲染都 dispatch 一次 setState；
  // 再加上 getBoundingClientRect() 的**亚像素**高度每次测量会轻微抖动，
  // 于是「测量 → setRowH → 重渲染 → 再测量」永不收敛 —— 大数据量（选“今年”>80 行进虚拟滚动）切分店时
  // 直接触发 React #185（Maximum update depth exceeded）。取整到整数像素即可让测量结果稳定。
  useLayoutEffect(() => {
    if (!useVirtual) return
    const trs = tableRef.current?.querySelectorAll('tbody tr[data-vi]')
    if (!trs || trs.length === 0) return
    setRowH(prev => {
      const base = prev.length === rows.length ? prev : new Array<number>(rows.length).fill(0)
      let next: number[] | null = null
      trs.forEach(tr => {
        const gi = Number(tr.getAttribute('data-vi'))
        if (!Number.isFinite(gi) || gi < 0) return
        const h = Math.round((tr as HTMLElement).getBoundingClientRect().height)
        if (h > 0 && Math.abs((base[gi] || 0) - h) > 0.5) {
          if (!next) next = base.slice()
          next[gi] = h
        }
      })
      return next || prev
    })
  }, [rows, useVirtual, tableW, scrollTop])
  const virtual = useMemo(() => {
    if (!useVirtual) return { startIdx: 0, endIdx: rows.length, spacerTop: 0, spacerBottom: 0 }
    const { prefix, total } = rowPrefix
    const containerH = scrollRef.current?.clientHeight || 600
    // 二分找可见首行（第一行底部 prefix[i+1] > scrollTop）
    let lo = 0, hi = rows.length - 1, first = rows.length
    while (lo <= hi) {
      const mid = (lo + hi) >> 1
      if (prefix[mid + 1] > scrollTop) { first = mid; hi = mid - 1 } else lo = mid + 1
    }
    let last = first
    while (last < rows.length && prefix[last] < scrollTop + containerH) last++
    const startIdx = Math.max(0, first - 8)
    const endIdx = Math.min(rows.length, last + 8)
    return { startIdx, endIdx, spacerTop: prefix[startIdx], spacerBottom: total - prefix[endIdx] }
  }, [rows.length, useVirtual, scrollTop, rowPrefix])
  const totalOf = (r: StockInout) => {
    const inQ = parseFloat(String(r.inQuantity ?? 0)) || 0
    const outQ = parseFloat(String(r.outQuantity ?? 0)) || 0
    const price = parseFloat(String(r.price ?? 0)) || 0
    return (inQ - outQ) * price
  }
  const typeLabel = (t?: string) => (t === 'Drinks' ? 'Service Line' : t) || '-'
  // 创建人昵称（对齐旧系统：username → nickname 展示）
  const nickOf = (u?: string) => {
    if (!u) return '-'
    return nicknameMap.get(u) || u
  }
  /** 时间戳显示（2026-09-19T11:22:33 → 2026-09-19 11:22:33） */
  const stampOf = (v?: string) => (v ? String(v).replace('T', ' ').substring(0, 19) : '-')
  /** 创建人那一格的悬浮提示：创建人/创建时间 + 编辑人/编辑时间（编辑过才显示后两行） */
  const creatorTip = (r: any) => {
    const lines = [`创建人: ${nickOf(r.createdBy)}`, `创建时间: ${stampOf(r.createdAt)}`]
    if (r.updatedBy) lines.push(`编辑人: ${nickOf(r.updatedBy)}`, `编辑时间: ${stampOf(r.updatedAt)}`)
    return lines.join('\n')
  }

  // ---- 日历（对齐 calendar-popup） ----
  const datePickerRef = useRef<HTMLDivElement>(null)
  const [calPos, setCalPos] = useState<{ top: number; left: number } | null>(null)
  const openCalendar = () => {
    const s = dateRange.start ? new Date(dateRange.start + 'T00:00:00') : new Date()
    const e = dateRange.end ? new Date(dateRange.end + 'T00:00:00') : new Date()
    setCalStart(s); setCalEnd(e)
    setCalYear(s.getFullYear()); setCalMonth(s.getMonth())
    // 对齐旧系统 toggleCalendar：基于 date-range-picker 的位置动态定位（下方 8px）
    // 小屏防溢出：弹窗左缘不超出视口（左对齐输入框，靠右时夹紧）
    const rect = datePickerRef.current?.getBoundingClientRect()
    if (rect) {
      const popupW = 300
      let left = rect.left
      if (left + popupW > window.innerWidth - 8) left = Math.max(8, window.innerWidth - popupW - 8)
      setCalPos({ top: rect.bottom + 8, left })
    }
    setCalOpen(true)
  }
  const calDays = useMemo(() => {
    const first = new Date(calYear, calMonth, 1)
    const startWeek = first.getDay()
    const daysInMonth = new Date(calYear, calMonth + 1, 0).getDate()
    const prevDays = new Date(calYear, calMonth, 0).getDate()
    const cells: { d: number; y: number; m: number; other: boolean }[] = []
    for (let i = startWeek - 1; i >= 0; i--) cells.push({ d: prevDays - i, y: calYear, m: calMonth - 1, other: true })
    for (let d = 1; d <= daysInMonth; d++) cells.push({ d, y: calYear, m: calMonth, other: false })
    let rem = cells.length % 7
    if (rem !== 0) for (let d = 1; d <= 7 - rem; d++) cells.push({ d, y: calYear, m: calMonth + 1, other: true })
    return cells
  }, [calYear, calMonth])
  const inRange = (y: number, m: number, d: number) => {
    const t = new Date(y, m, d).getTime()
    const s = calStart?.getTime()
    const p = calPreview?.getTime()
    if (s && p) return t > Math.min(s, p) && t < Math.max(s, p)
    return false
  }
  const pickDay = (y: number, m: number, d: number) => {
    const date = new Date(y, m, d)
    if (!calStart || (calStart && calEnd)) {
      setCalStart(date); setCalEnd(null); setCalPreview(null)
    } else {
      if (date < calStart) { setCalEnd(calStart); setCalStart(date) } else setCalEnd(date)
      setCalPreview(null)
      // 完成后关闭并应用
      const s = date < calStart ? date : calStart
      const e = date < calStart ? calStart : date
      setCalOpen(false)
      setDateRange({ start: fmtDate(s), end: fmtDate(e) })
      setAllTime(false)   // 手动选了日期范围 → 退出全时段
      setPage(0)
    }
  }
  const pickQuick = (key: string) => {
    // 「全时段」：不传日期，便于跨月搜某个备注编号/货品（2026-10-27）
    if (key === 'allTime') {
      setAllTime(true)
      setQuickLabel('全时段')
      setQuickOpen(false); setPage(0)
      return
    }
    const [s, e] = QUICK_RANGES[key]
    setDateRange({ start: fmtDate(s), end: fmtDate(e) })
    setAllTime(false)   // 快速选时段 → 退出全时段
    setQuickLabel(QUICK_LABELS[QUICK_KEYS.indexOf(key)] || '')
    setQuickOpen(false); setPage(0)
  }

  // ---- 新增记录（对齐 date-rows-modal → 行内新增） ----
  const dateInputRef = useRef<HTMLInputElement>(null)
  // 备注 placeholder（对齐旧系统：中央保持原样，J1/J2/J3 改为“输入备注（发票号码/损耗）”）
  const remarkPlaceholder = system === 'central' ? '输入备注（可选）' : '输入备注（发票号码/损耗）'
  const closeRowsModal = () => {
    setRowsModal(false)
    setRowsForm(prev => ({ ...prev, remark: '' })) // 对齐旧系统 closeDateRowsModal：关闭时清空备注
  }
  const showDateRowsModal = () => {
    setRowsForm({ date: fmtDate(new Date()), count: '1', remark: '' })
    setRowsModal(true)
    // 对齐旧系统 showDateRowsModal：聚焦到日期输入框
    setTimeout(() => dateInputRef.current?.focus(), 100)
  }
  const createMultipleRows = () => {
    const selectedDate = rowsForm.date
    const rowsCount = parseInt(rowsForm.count) || 0
    // 对齐旧系统 createMultipleRows 输入验证
    if (!selectedDate) { showMsg('请选择日期', 'error'); return }
    if (!rowsCount || rowsCount < 1 || rowsCount > 50) { showMsg('请输入有效的行数（1-50）', 'error'); return }
    const n = Math.min(Math.max(rowsCount, 1), 50)
    const newOnes: NewRow[] = []
    for (let i = 0; i < n; i++) {
      newOnes.push({
        key: 'new-' + Date.now() + '-' + (newRowCounter.current++),
        date: selectedDate, codeNumber: '', productName: '',
        inQty: '', outQty: '', target: system, specification: '', price: '', priceMode: 'manual',
        type: '', remarkChecked: false, remarkPrefix: '', remarkSuffix: '', receiver: '', remark: rowsForm.remark,
      })
    }
    setNewRows(prev => [...prev, ...newOnes])
    setRowsModal(false)
    // 对齐旧系统 createMultipleRows：成功创建 N 行 toast
    showMsg(`成功创建 ${n} 行记录`)
    // 创建空行后自动滚动到待填写位置
    setTimeout(() => {
      const sc = scrollRef.current
      const newRow = document.querySelector('#stock-table tbody tr.new-row')
      if (sc && newRow) {
        sc.scrollTop = Math.max(0, (newRow as HTMLElement).offsetTop - (((document.querySelector('#stock-table thead') as HTMLElement | null)?.offsetHeight) || 40) - 8)
      }
    }, 200)
  }
  /** 快速追加一行（快捷键 Ctrl+A，对齐旧系统 appendNewStockRow） */
  const appendNewRow = () => {
    const row: NewRow = {
      key: 'new-' + Date.now() + '-' + (newRowCounter.current++),
      date: fmtDate(new Date()), codeNumber: '', productName: '',
      inQty: '', outQty: '', target: system, specification: '', price: '', priceMode: 'manual',
      type: '', remarkChecked: false, remarkPrefix: '', remarkSuffix: '', receiver: '', remark: '',
    }
    setNewRows(prev => [...prev, row])
    setTimeout(() => {
      const sc = scrollRef.current
      const newRow = document.querySelector('#stock-table tbody tr.new-row')
      if (sc && newRow) {
        sc.scrollTop = Math.max(0, (newRow as HTMLElement).offsetTop - (((document.querySelector('#stock-table thead') as HTMLElement | null)?.offsetHeight) || 40) - 8)
      }
    }, 200)
  }
  const patchNew = (key: string, patch: Partial<NewRow>) => {
    setNewRows(prev => prev.map(r => r.key === key ? { ...r, ...patch } : r))
    // 用户勾上「货品备注」→ 立刻撤掉该行的拦截高亮
    if (patch.remarkChecked === true) setRemarkHintKeys(prev => prev.filter(k => k !== key))
  }
  const computePrefix = (name: string) => {
    const clean = (name || '').trim().toUpperCase()
    const words = clean.split(/\s+/).filter(Boolean)
    if (words.length === 0) return ''
    const alnum = (s: string) => (s.replace(/[^\p{L}\p{N}]/gu, ''))
    if (words.length === 1) return alnum(words[0]).substring(0, 2)
    return (alnum(words[0])[0] || '') + (alnum(words[1])[0] || '')
  }
  /** 备注编号选择器：拉取该货品在库的编号 + 各自剩余量（key = 行键，用于定位是哪一行在选）
   *  出货时用户直接从这里挑一个在库编号，不必再跑到「货品备注」页看/扣数量 */
  const openRemarkPicker = async (key: string, productName: string, btn?: HTMLElement | null) => {
    if (!productName) { showMsg('请先选择货品', 'info'); return }
    if (remarkPickFor === key) { setRemarkPickFor(null); return }  // 再点一次收起
    remarkPickFiredRef.current = false
    if (btn) {
      const r = btn.getBoundingClientRect()
      const GAP = 4, MIN_H = 140
      const below = window.innerHeight - r.bottom - GAP - 8
      const above = r.top - GAP - 8
      // 上下都放不下时，按空间大的一侧展开并限高（与 Combobox 同一套算法）
      const up = above > below && above >= MIN_H
      setRemarkPickPos({
        top: up ? undefined : Math.round(r.bottom + GAP),
        bottom: up ? Math.round(window.innerHeight - r.top + GAP) : undefined,
        left: Math.round(r.left),
        minWidth: 220,
        maxHeight: Math.round(Math.max(MIN_H, Math.min(300, up ? above : below))),
      })
    }
    setRemarkPickFor(key)
    setRemarkPickLoading(true)
    setRemarkPickOpts([])
    try {
      const list = await getRemarkCodeOptions(productName, system)
      setRemarkPickOpts(list || [])
    } catch { setRemarkPickOpts([]) } finally { setRemarkPickLoading(false) }
  }
  /** 备注编号选择器浮层（新增行/编辑行共用） */
  const renderRemarkPicker = (key: string, onPick: (remarkNumber: string) => void, currentValue?: string) => {
    if (remarkPickFor !== key || !remarkPickPos) return null
    // 当前已选中的编号：调用方给的是「编号后缀」（如 195）或完整编号（如 SA-195），两种都归一成后缀比对
    const curRaw = String(currentValue || '').trim().toUpperCase()
    const cur = curRaw.indexOf('-') >= 0 ? curRaw.slice(curRaw.lastIndexOf('-') + 1) : curRaw
    const suffixOf = (rn: string) => {
      const v = String(rn || '').toUpperCase()
      return v.indexOf('-') >= 0 ? v.slice(v.lastIndexOf('-') + 1) : v
    }
    return createPortal(
      // 样式内联：浮层 portal 到 body，不在 .sio-root 作用域内（class 选择器命中不到）；
      // sio-combo-panel 只用于滚动条（伪元素没法内联）。与货品下拉选单同一套外观。
      <div className="remark-pick sio-combo-panel" onMouseDown={(e) => e.preventDefault()}
        style={{
          position: 'fixed', zIndex: 9999,
          top: remarkPickPos.top ?? 'auto', bottom: remarkPickPos.bottom ?? 'auto',
          left: remarkPickPos.left, minWidth: remarkPickPos.minWidth, maxHeight: remarkPickPos.maxHeight,
          background: '#fff', border: '2px solid #f99e00', borderRadius: 10,
          boxShadow: '0 10px 28px rgba(88,62,4,.18), 0 2px 6px rgba(88,62,4,.10)',
          padding: 6, overflow: 'auto', overscrollBehavior: 'contain', textAlign: 'left',
          animation: 'sioComboPop .12s ease-out',
        }}>
        {remarkPickLoading && <div style={{ padding: '14px', color: '#9ca3af', fontSize: 15, textAlign: 'center' }}>加载中…</div>}
        {!remarkPickLoading && remarkPickOpts.length === 0 && (
          <div style={{ padding: '14px', color: '#9ca3af', fontSize: 15, textAlign: 'center' }}>该货品当前没有在库备注编号</div>
        )}
        {!remarkPickLoading && remarkPickOpts.map((o, i) => (
          <div key={o.remark_number} className={'remark-pick-item' + (suffixOf(o.remark_number) === cur && cur !== '' ? ' active' : '')}
            style={{
              display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 12, padding: '10px 14px', borderRadius: 8, cursor: 'pointer',
              fontSize: 16, lineHeight: 1.35, whiteSpace: 'nowrap', borderTop: i > 0 ? '1px solid #f1ece2' : 'none',
              transition: 'background .12s ease, box-shadow .12s ease',
              // 已选中项：常亮底色 + 左侧色条（否则用户看不出当前选的是哪条）
              background: suffixOf(o.remark_number) === cur && cur !== '' ? '#fff4e0' : 'transparent',
              boxShadow: suffixOf(o.remark_number) === cur && cur !== '' ? 'inset 3px 0 0 #f99e00' : 'none',
              fontWeight: suffixOf(o.remark_number) === cur && cur !== '' ? 700 : 400,
            }}
            onMouseEnter={e => { e.currentTarget.style.background = '#fff4e0'; e.currentTarget.style.boxShadow = 'inset 3px 0 0 #f99e00' }}
            onMouseLeave={e => {
              const on = suffixOf(o.remark_number) === cur && cur !== ''
              e.currentTarget.style.background = on ? '#fff4e0' : 'transparent'
              e.currentTarget.style.boxShadow = on ? 'inset 3px 0 0 #f99e00' : 'none'
            }}
            onMouseDown={(e) => {
              e.preventDefault(); e.stopPropagation()
              if (remarkPickFiredRef.current) return
              remarkPickFiredRef.current = true
              onPick(o.remark_number); setRemarkPickFor(null)
            }}
            onClick={() => {
              if (remarkPickFiredRef.current) return
              remarkPickFiredRef.current = true
              onPick(o.remark_number); setRemarkPickFor(null)
            }}>
            <span style={{ fontWeight: 600 }}>{o.remark_number}</span>
            <span style={{ color: '#6b7280', fontSize: 14 }}>
              剩余 {Number(o.available).toFixed(3)}{o.specification ? ' ' + o.specification : ''}
            </span>
          </div>
        ))}
      </div>,
      document.body,
    )
  }
  const onPickProduct = async (key: string, name: string, hintCode?: string) => {
    if (!name) return
    const row = newRowsRef.current.find(r => r.key === key)
    // 出货量在进入时就抓下来：后面有 await，期间实时刷新会重渲染表格，事后再读 DOM/state 可能已空
    const qtyAtPick = pickRowOutQty(key, row)
    try {
      const list = await getProducts(system)
      // 同名多供应商（一个供应商一行）时按所点那条的编号定位，否则退回第一行（老行为）
      const wantCode = String(hintCode || row?.codeNumber || '').toUpperCase()
      const byName = (list || []).filter((p: any) => p.product_name === name)
      let hit = (wantCode && byName.find((p: any) => String(p.product_code || '').toUpperCase() === wantCode)) || byName[0]
      // 选择货品后：若有出库数量则按该数量加载价格+库存，否则加载全部价格（对齐旧系统）
      const reqQty = row && parseFloat(row.outQty) > 0 ? parseFloat(row.outQty) : 0
      let priceList = await getPriceStock(name, hit?.product_code || undefined, reqQty || undefined, system)
      // 用户只点了货品名（没点具体编号）：同名多供应商里如果这行没库存，
      // 自动改用「有库存的那一家」（旧行为固定取台账第一行，可能正好是没货的，出货就只能空着）
      if (!wantCode && byName.length > 1 && (!priceList || priceList.length === 0)) {
        for (const cand of byName) {
          const code2 = String(cand.product_code || '')
          if (!code2 || code2 === String(hit?.product_code || '')) continue
          try {
            const l2 = await getPriceStock(name, code2, reqQty || undefined, system)
            if (l2 && l2.length > 0) { hit = cand; priceList = l2; break }
          } catch { /* try next */ }
        }
      }
      const autoCode = hit ? hit.product_code || '' : (row?.codeNumber || '')
      // 每行独立保存价格/库存选项（避免多行新增时互相覆盖）
      // 对齐旧系统 handleProductChange：选货品后自动补全编号/规格/类型/价格
      const spec = (hit && hit.specification) ? hit.specification : (row?.specification || '')
      let cat = (hit && hit.category) ? hit.category : (row?.type || '')
      if (cat === 'Drinks' || (cat && cat.toLowerCase() === 'service line')) cat = 'Service Line'
      // 方向决定价格模式：进货 → 手动单价（货品种类有单价则抓取，抓不到留空由保存校验拦下）；出货/未填数量 → 下拉（HIFO/自行选价）
      const isIncoming = parseFloat(row?.inQty || '0') > 0
      if (isIncoming) {
        const dp = await fetchDefaultPrice(name, autoCode || undefined)
        patchNew(key, {
          codeNumber: autoCode, remarkPrefix: computePrefix(name),
          specification: spec,
          type: cat || row?.type || '',
          supplier: hit?.supplier ? String(hit.supplier) : '',
          // 进货 → 收货单位同步为该家供应商（与 onPickCode 一致；换供应商时跟着换）
          receiver: hit?.supplier ? String(hit.supplier) : row?.receiver,
          stockOptions: priceList || [],
          price: dp !== null ? dp : '',
          priceMode: 'manual',
        })
      } else {
        patchNew(key, {
          codeNumber: autoCode, remarkPrefix: computePrefix(name),
          specification: spec,
          type: cat || row?.type || '',
          supplier: hit?.supplier ? String(hit.supplier) : '',
          stockOptions: priceList || [],
          // 出货：换货品后旧价失效，直接带出 HIFO 最高价那层（不够跨层时留空让用户选/拆行）
          price: autoPickHifoPrice(priceList, qtyAtPick) ?? '',
          priceMode: 'batch', // 出货：显示价格下拉（无库存显示「暂无库存价格」+ 手动输入选项，对齐旧系统）
        })
        // 出货量已填、货品后选 → 刷新 HIFO 拆行提示
        await refreshHifoSplitHint(key, qtyAtPick, name, autoCode || undefined)
      }
    } catch { /* ignore */ }
  }
  /** 选择编号后自动回填货品（对齐旧系统 handleCodeNumberChange：code → 货品名/规格/类型/供应商/价格） */
  const onPickCode = async (key: string, code: string) => {
    if (!code) return
    const row = newRowsRef.current.find(r => r.key === key)
    const qtyAtPick = pickRowOutQty(key, row)
    try {
      const list = await getProducts(system)
      const hit = (list || []).find((p: any) => String(p.product_code || '').toUpperCase() === String(code).toUpperCase())
      const name = hit?.product_name ? String(hit.product_name) : (row?.productName || '')
      if (!name) return
      // 与 onPickProduct 同款：按出库数量加载价格+库存
      const reqQty = row && parseFloat(row.outQty) > 0 ? parseFloat(row.outQty) : 0
      const priceList = await getPriceStock(name, code || undefined, reqQty || undefined, system)
      const spec = hit?.specification ? String(hit.specification) : (row?.specification || '')
      let cat = hit?.category ? String(hit.category) : (row?.type || '')
      if (cat === 'Drinks' || (cat && cat.toLowerCase() === 'service line')) cat = 'Service Line'
      // 方向决定价格模式：进货 → 手动单价（货品种类有单价则抓取，抓不到留空由保存校验拦下）；出货/未填数量 → 下拉
      const isIncoming = parseFloat(row?.inQty || '0') > 0
      if (isIncoming) {
        const dp = await fetchDefaultPrice(name, code || undefined)
        patchNew(key, {
          productName: name,
          codeNumber: code,
          remarkPrefix: computePrefix(name),
          specification: spec,
          type: cat || row?.type || '',
          supplier: hit?.supplier ? String(hit.supplier) : (row?.supplier || ''),
          stockOptions: priceList || [],
          price: dp !== null ? dp : '',
          priceMode: 'manual',
          receiver: hit?.supplier ? String(hit.supplier) : row?.receiver,
        })
      } else {
        patchNew(key, {
          productName: name,
          codeNumber: code,
          remarkPrefix: computePrefix(name),
          specification: spec,
          type: cat || row?.type || '',
          supplier: hit?.supplier ? String(hit.supplier) : (row?.supplier || ''),
          stockOptions: priceList || [],
          // 出货：选编号后同 onPickProduct，带出 HIFO 最高价那层
          price: autoPickHifoPrice(priceList, qtyAtPick) ?? '',
          priceMode: 'batch', // 出货：显示价格下拉（无库存显示「暂无库存价格」+ 手动输入选项，对齐旧系统）
          receiver: parseFloat(row?.inQty || '0') > 0 && hit?.supplier ? String(hit.supplier) : row?.receiver,
        })
        await refreshHifoSplitHint(key, qtyAtPick, name, code)
      }
    } catch { /* ignore */ }
  }
  /** 编辑行：按货品种类（第一次新增创建货品保存的资料）自动回填 —— 与新增行 onPickProduct/onPickCode 同一套逻辑：
   *  编号、规格、类型、供应商；进货 → 抓取货品默认单价（抓不到留空，由保存校验拦下）并把收货单位锁为供应商；
   *  出货 → 清空单价进入价格批次下拉模式，并按出货数量加载价格+库存选项 */
  const applyProductToEdit = async (id: number, hit: any, name: string, code: string) => {
    const draft = editDrafts[id] || {}
    let cat = String(hit.category || '')
    if (cat === 'Drinks' || (cat && cat.toLowerCase() === 'service line')) cat = 'Service Line'
    const sup = hit.supplier ? String(hit.supplier) : ''
    const outQ = parseFloat(draft.outQuantity || '0') || 0
    const inQ = parseFloat(draft.inQuantity || '0') || 0
    const patch: Record<string, string> = {
      productName: name,
      codeNumber: code,
      specification: hit.specification ? String(hit.specification) : (draft.specification || ''),
      type: cat || draft.type || '',
      supplier: sup,
    }
    if (inQ > 0) {
      // 进货：单价抓取货品种类默认单价；换货品后旧单价已失效，抓不到就留空由保存校验拦下
      const dp = await fetchDefaultPrice(name, code || undefined)
      patch.price = dp !== null ? dp : ''
      patch.priceMode = 'manual'
      if (sup) patch.receiver = sup
    } else if (outQ > 0) {
      // 出货：切换货品后旧单价失效 → 重拉价格批次，并带出 HIFO 最高价那层（要跨层则留空）
      patch.price = ''
      patch.priceMode = 'batch'
      try {
        const list = await getPriceStock(name, code || undefined, outQ, system)
        setEditPriceOptions(prev => ({ ...prev, [id]: list || [] }))
        patch.price = autoPickHifoPrice(list, String(outQ)) ?? ''
      } catch { setEditPriceOptions(prev => ({ ...prev, [id]: [] })) }
    }
    setEditDrafts(prev => ({ ...prev, [id]: { ...prev[id], ...patch } }))
  }
  /** 编辑模式：选择货品 → 按货品种类自动回填（对齐新增行 onPickProduct） */
  const onEditPickProduct = async (id: number, name: string, hintCode?: string) => {
    if (!name) return
    try {
      const list = await getProducts(system)
      // 同名多供应商时按所点那条的编号定位（与新增行同口径），否则退回第一行
      const wantCode = String(hintCode || (editDrafts[id] || {}).codeNumber || '').toUpperCase()
      const byName = (list || []).filter((p: any) => p.product_name === name)
      const hit = (wantCode && byName.find((p: any) => String(p.product_code || '').toUpperCase() === wantCode)) || byName[0]
      if (!hit) return
      await applyProductToEdit(id, hit, name, hit.product_code || (editDrafts[id] || {}).codeNumber || '')
    } catch { /* ignore */ }
  }
  /** 编辑模式：选择编号 → 按货品种类自动回填货品名及全部关联资料（对齐新增行 onPickCode） */
  const onEditPickCode = async (id: number, code: string) => {
    if (!code) return
    try {
      const list = await getProducts(system)
      const hit = (list || []).find((p: any) => String(p.product_code || '').toUpperCase() === String(code).toUpperCase())
      if (!hit?.product_name) return
      await applyProductToEdit(id, hit, String(hit.product_name), code)
    } catch { /* ignore */ }
  }
  /** 编辑行：进货数量变化 → 单价自动抓取货品种类默认单价；抓不到就保持这一行原单价不动 */
  const handleEditInQty = async (id: number, v: string) => {
    const draft = editDrafts[id] || {}
    setEditDrafts(prev => ({
      ...prev,
      [id]: {
        ...prev[id],
        inQuantity: v,
        outQuantity: parseFloat(v) > 0 ? '0' : prev[id].outQuantity,
        // 进货 → 收货单位（供应商列）自动填入货品供应商（对齐新增行 handleInQty）
        receiver: parseFloat(v) > 0 && prev[id].supplier ? prev[id].supplier : prev[id].receiver,
      },
    }))
    // 抓不到默认单价 → 不动这一行已有的单价（编辑数量不该把已记好的单价擦掉）
    if (draft.productName && parseFloat(v) > 0) {
      const dp = await fetchDefaultPrice(draft.productName, draft.codeNumber || undefined)
      if (dp !== null) setEditDrafts(prev => ({ ...prev, [id]: { ...prev[id], price: dp } }))
    }
  }
  /** HIFO 拆行（对齐 hifoAutoSplit） */
  /** 进货默认单价：优先货品种类里维护的 price，无则返回 null（回退 HIFO 最高单价） */
  const fetchDefaultPrice = async (productName: string, codeNumber?: string): Promise<string | null> => {
    try {
      const dp = await getProductDefaultPrice(productName, codeNumber, system)
      // 单价 0 也是合法单价（RM0 货品需要记录）
      if (dp !== null && dp !== undefined && Number(dp) >= 0) return String(dp)
    } catch { /* ignore */ }
    return null
  }
  /** 出货自动带价：HIFO 最高价那层库存够 → 返回它的价格；要跨多层或没库存 → null（留给用户选/拆行）。
   *  列表来自后端 price-stock / price-batches，两者都按价格降序，故第一条即最高价那层。 */
  const autoPickHifoPrice = (list: { price: string; available_stock: number }[] | undefined, qtyRaw: string): string | null => {
    const need = parseFloat(qtyRaw) || 0
    if (need <= 0 || !list || list.length === 0) return null
    return Number(list[0].available_stock) >= need ? String(list[0].price) : null
  }
  /** 金额框点一次即全选（对齐旧系统 handleInputFocus / 货品种类页 selectAllOnFocus）：
   *  框里已有数字时可以直接打新金额整段替换，不用先双击。
   *  setTimeout(0) 必须有：onFocus 早于浏览器把光标落到点击位置，直接 select() 会被随后的落位取消。 */
  const selectAllOnFocus = (e: React.FocusEvent<HTMLInputElement>) => {
    setTimeout(() => e.target.select(), 0)
  }
  /** 进货数量变化（互斥 + 单价自动抓取：货品种类有单价则抓取，无单价则 0.00） */
  /** 编辑行：出货数量变化 → 互斥 + 按该数量重新加载价格+库存选项（对齐新增行 handleOutQty，不拆行） */
  const handleEditOutQty = (id: number, v: string) => {
    const draft = editDrafts[id] || {}
    setEditDrafts(prev => ({
      ...prev,
      [id]: {
        ...prev[id],
        outQuantity: v,
        inQuantity: parseFloat(v) > 0 ? '0' : prev[id].inQuantity,
        priceMode: parseFloat(v) > 0 ? 'batch' : prev[id].priceMode,
      },
    }))
    if (draft.productName && parseFloat(v) > 0) {
      getPriceStock(draft.productName, draft.codeNumber || undefined, parseFloat(v), system)
        .then((list) => { if (list && list.length) setEditPriceOptions(prev => ({ ...prev, [id]: list })) })
        .catch(() => {})
    }
  }
  const handleInQty = async (key: string, v: string) => {
    const row = newRowsRef.current.find(r => r.key === key)
    // 转成进货 → 之前的 HIFO 拆行作废
    setNewRows(prev => prev.filter(r => !(r.hifoBase === key)))
    patchNew(key, { hifoTiers: 0, hifoSplitQty: '' })
    patchNew(key, {
      inQty: v,
      outQty: parseFloat(v) > 0 ? '0' : row?.outQty || '',
      // 中央进货：收货单位默认中央（对齐旧系统）
      target: system === 'central' && parseFloat(v) > 0 ? 'central' : row?.target || '',
      // 明确进货 → 自动填入货品供应商（锁死）
      receiver: parseFloat(v) > 0 && row?.supplier ? row.supplier : row?.receiver,
    })
    // 进货数量变化 → 单价自动抓取（所有系统生效）：抓不到货品种类默认单价就留空，
    // 交给保存校验拦住「忘填单价」；想记 RM0 的人手打 0，仍然合法
    if (row && row.productName && parseFloat(v) > 0) {
      const dp = await fetchDefaultPrice(row.productName, row.codeNumber || undefined)
      patchNew(key, { price: dp !== null ? dp : '', priceMode: 'manual' })
    }
  }
  /** 取某新增行当前出货量：DOM 优先（刚输入的最新值），state 兜底 */
  const pickRowOutQty = (key: string, row?: NewRow): string => {
    const trs = Array.from(document.querySelectorAll('#stock-table tbody tr.new-row'))
    const idx = newRowsRef.current.findIndex(r => r.key === key)
    if (idx >= 0 && trs[idx]) {
      const inp = trs[idx].querySelector('input.out-qty') as HTMLInputElement | null
      if (inp && inp.value) return inp.value
    }
    return row?.outQty || ''
  }

  /** 判断这次出货要不要走 HIFO 多层：要则在该行显示「HIFO 拆 N 行」按钮。
   *  ⚠ 只提示、不改写用户输入的数量——用户填 80 就应保持 80，拆行由用户点按钮触发。 */
  const refreshHifoSplitHint = async (key: string, outQtyRaw: string, productName: string, codeNumber?: string) => {
    const outQty = parseFloat(outQtyRaw) || 0
    setNewRows(prev => prev.filter(r => !(r.hifoBase === key)))   // 数量/货品变了 → 之前拆出来的行作废
    patchNew(key, { hifoTiers: 0, hifoSplitQty: '' })
    if (outQty <= 0 || !productName) return
    try {
      const batches = await getPriceBatches(productName, codeNumber || undefined, system)
      if (!batches || batches.length === 0) return
      const top = batches[0]
      if (top.available_stock >= outQty) return                  // 最高价那层就够 → 不提示
      let remaining = outQty, tiers = 0
      for (const b of batches) { if (remaining <= 0) break; const d = Math.min(remaining, b.available_stock); if (d > 0) tiers++; remaining = Math.round((remaining - d) * 1000) / 1000 }
      if (tiers > 1) patchNew(key, { hifoTiers: tiers, hifoSplitQty: String(outQty) })
    } catch { /* ignore */ }
  }

  /** 按 HIFO 真正拆行：第一层留在原行，其余插到其后（用户点「HIFO 拆行」按钮才执行） */
  const applyHifoSplit = async (key: string, outQtyRaw: string, productName: string, codeNumber?: string) => {
    const outQty = parseFloat(outQtyRaw) || 0
    if (outQty <= 0 || !productName) return
    setNewRows(prev => prev.filter(r => !(r.hifoBase === key)))
    try {
      const batches = await getPriceBatches(productName, codeNumber || undefined, system)
      if (!batches || batches.length === 0) return
      const totalStock = batches.reduce((s, b) => s + b.available_stock, 0)
      if (outQty > totalStock) {
        showMsg(`总库存不足！需要 ${outQty}，可用 ${totalStock.toFixed(3)}`, 'error'); return
      }
      let remaining = outQty
      const splitRows: { key: string; price: string; qty: string }[] = []
      for (let i = 0; i < batches.length && remaining > 0; i++) {
        const b = batches[i]
        const deduct = Math.min(remaining, b.available_stock)
        remaining = Math.round((remaining - deduct) * 1000) / 1000
        if (i === 0) patchNew(key, { outQty: String(deduct), price: b.price, priceMode: 'batch', hifoTiers: 0, hifoSplitQty: '' })
        else splitRows.push({ key: 'new-' + Date.now() + '-' + (newRowCounter.current++), price: b.price, qty: String(deduct) })
      }
      if (splitRows.length > 0) {
        setNewRows(prev => {
          const idx = prev.findIndex(r => r.key === key)
          if (idx < 0) return prev
          const base = prev[idx]
          const next = [...prev]
          next.splice(idx + 1, 0, ...splitRows.map(sr => ({
            ...base, key: sr.key, outQty: sr.qty, price: sr.price, priceMode: 'batch' as string, inQty: '0', hifoBase: key,
            hifoTiers: 0, hifoSplitQty: '',
          })))
          return next
        })
        showMsg(`已按 HIFO 拆分为 ${splitRows.length + 1} 行（最高价先出）`, 'success')
      }
    } catch { /* ignore */ }
  }

  const handleOutQty = async (key: string, v: string) => {
    const row = newRowsRef.current.find(r => r.key === key)
    patchNew(key, {
      outQty: v,
      inQty: parseFloat(v) > 0 ? '0' : row?.inQty || '',
      // 中央出货数量为 0（含进货行）→ 收货单位锁死为中央（对齐旧系统 handleNewRowOutQuantityChange）
      target: system === 'central' ? (parseFloat(v) > 0 ? (row?.target || '') : 'central') : row?.target || '',
      // 出货 → 价格下拉模式（无库存显示「暂无库存价格」+ 手动输入选项，对齐旧系统）
      priceMode: parseFloat(v) > 0 ? 'batch' : row?.priceMode || 'manual',
    })
    // 出库数量变化 → 用该数量重新加载价格+库存列表（对齐旧系统 loadNewRowProductPricesWithStock，所有系统生效）
    if (row && row.productName && parseFloat(v) > 0) {
      getPriceStock(row.productName, row.codeNumber || undefined, parseFloat(v), system)
        .then((list) => {
          // 无库存 → 清空旧价格与选项（出货不再允许手输价格），保存时会被「请选择价格」校验拦下
          if (!list || !list.length) { patchNew(key, { stockOptions: [], price: '' }); return }
          // 最高价那层够用就自动带价（HIFO 先出最高价）；该行已手选过价格则不覆盖用户的选择
          const auto = row.price ? null : autoPickHifoPrice(list, v)
          patchNew(key, auto ? { stockOptions: list, price: auto } : { stockOptions: list })
        })
        .catch(() => {})
    }
    if (!row?.productName) return
    await refreshHifoSplitHint(key, v, row.productName, row.codeNumber || undefined)
  }

  /** 批量保存新增行（对齐 batchSaveNewRows）。传 onlyKeys 则只保存这几行（Ctrl+S 保存当前行用） */
  const saveNewRows = async (onlyKeys?: string[]) => {
    if (savingRef.current) return // 防连点/重复提交（ref 才拦得住同一帧的第二次点击）
    const targets = onlyKeys ? newRows.filter(r => onlyKeys.includes(r.key)) : newRows
    if (targets.length === 0) { showMsg('没有需要保存的新记录', 'info'); return }
    savingRef.current = true
    setSaving(true)
    try {
      // ====== 校验（对齐旧系统 batchSaveNewRows）======
      // 完全空行跳过；有内容的行必须：货品/规格/收货人齐全、数量非负且至少一项>0、
      // 货品与编号必须存在于货品种类、中央出货必须选择目标单位、单价合法
      const valid: NewRow[] = []
      for (const row of targets) {
        const inQ0 = parseFloat(row.inQty || '0') || 0
        const outQ0 = parseFloat(row.outQty || '0') || 0
        const priceStr0 = (row.price ?? '').toString().trim()
        const completelyEmpty = !row.productName && inQ0 === 0 && outQ0 === 0 && !row.specification && !row.receiver
          && priceStr0 === '' && !row.remark && !row.remarkChecked
        if (completelyEmpty) continue
        if (!row.productName || !row.specification || !row.receiver) {
          showMsg('请确保所有行都填写了货品名称、规格单位和收货人', 'error'); return
        }
        if (inQ0 < 0 || outQ0 < 0) { showMsg('行记录中存在负数数量', 'error'); return }
        if (inQ0 <= 0 && outQ0 <= 0) { showMsg('每行记录必须至少填入一项进货或出货数量', 'error'); return }
        // 下拉可手输，防手输不存在的货品/编号（对齐旧系统 saveNewRecord 存在性校验）
        if (productOptions.length > 0 && !productOptions.some(o => o.value === row.productName)) {
          showMsg('货品名称不存在，请从下拉列表中选择有效的货品', 'error'); return
        }
        if (row.codeNumber && codeOptions.length > 0 && !codeOptions.some(o => o.value === row.codeNumber)) {
          showMsg('货品编号不存在，请从下拉列表中选择有效的编号', 'error'); return
        }
        if (outQ0 > 0 && system === 'central' && !row.target) {
          showMsg('当有出库数量时，请选择目标系统（J1、J2或J3）', 'error'); return
        }
        if (outQ0 > 0 && (priceStr0 === '' || isNaN(parseFloat(priceStr0)))) {
          showMsg(`货品 [${row.productName}] 当前无可出库存或未选择库存价格，无法出货`, 'error'); return
        }
        if (priceStr0 === '' || isNaN(parseFloat(priceStr0)) || parseFloat(priceStr0) < 0) {
          showMsg(`货品 [${row.productName}] 单价不能为空且不能小于0`, 'error'); return
        }
        // 出货数量不得超过所选价格层的库存（防倒扣；后端仍会再校验一次）
        if (outQ0 > 0) {
          const hit = (row.stockOptions || []).find(p => parseFloat(String(p.price)) === parseFloat(priceStr0))
          if (hit && outQ0 > Number(hit.available_stock) + 1e-9) {
            showMsg(`货品 [${row.productName}] 价格 RM${Number(hit.price).toFixed(3)} 库存不足！可用 ${hit.available_stock}，请求出库 ${outQ0}（可用「HIFO 拆行」跨价格层出货）`, 'error'); return
          }
        }
        valid.push(row)
      }
      if (valid.length === 0) { showMsg('没有需要保存的新记录', 'info'); return }
      // 8/23 修复：库存校验已由后端在事务内完成，前端不再逐个请求 getPriceStock，
      // 避免保存时产生大量请求（请求风暴）。
      // 备注码查询缓存（同一产品只查一次，避免重复请求）
      const remarkCodesCache = new Map<string, string[]>()
      const codesOf = async (productName: string): Promise<string[]> => {
        let codes = remarkCodesCache.get(productName)
        if (codes === undefined) {
          codes = (await getRemarkCodes(productName, system)) || []
          remarkCodesCache.set(productName, codes)
        }
        return codes
      }
      // ====== 进货备注拦截（task 2026-11-03-inout-remark-required）======
      // 货品在「货品备注」里还有编号在库（净库存>0）→ 本次进货必须勾选「货品备注」，
      // 由后端自动生成备注编号；该货品的编号全部出完（无在库编号）时不拦，不勾选可直接保存。
      // 先整批校验一遍：要改的行一次性全部提示出来，省得用户逐行试错。
      const needRemarkRows: { key: string; productName: string; codes: string[] }[] = []
      for (const row of valid) {
        const inQ = parseFloat(row.inQty || '0') || 0
        if (inQ > 0 && !row.remarkChecked && row.productName) {
          const codes = await codesOf(row.productName)
          if (codes.length > 0) needRemarkRows.push({ key: row.key, productName: row.productName, codes })
        }
      }
      if (needRemarkRows.length > 0) {
        setRemarkHintKeys(needRemarkRows.map(r => r.key))
        const detail = needRemarkRows
          .map(r => r.productName + '（在库编号：' + r.codes.slice(0, 3).join('、') + (r.codes.length > 3 ? ' 等' : '') + '）')
          .join('；')
        showMsg('进货无法保存：' + detail + ' 还有备注编号在「货品备注」里没出完，请勾选对应行的「货品备注」复选框后再保存（系统会自动生成备注编号）；该货品的备注编号全部出完时，不勾选也能直接保存。', 'error', 9000)
        return
      }
      setRemarkHintKeys([])
      const savedIds: number[] = []
      const savedKeys: string[] = []
      const failedRows: { key: string; msg: string }[] = []
      // 逐行保存：成功一行摘一行，失败的行留在表单里（否则重试会把已成功的行再插一遍 → 库存翻倍）
      for (const row of valid) {
        try {
        const inQ = parseFloat(row.inQty || '0') || 0
        const outQ = parseFloat(row.outQty || '0') || 0
        const isIncoming = inQ > 0
        const isOutgoing = outQ > 0
        // 验证单价：不能为空且不能小于0（对齐旧系统 saveNewRowRecord；0 合法，RM0 需要记录）
        const priceStr = (row.price ?? '').toString().trim()
        if (priceStr === '' || isNaN(parseFloat(priceStr)) || parseFloat(priceStr) < 0) {
          failedRows.push({ key: row.key, msg: `货品 [${row.productName}] 单价不能为空且不能小于0` }); continue
        }
        // 备注编号（对齐旧系统：前缀-编号 拼接）——前缀和编号都填写才算完整编号，否则视为未填写（触发自动生成）
        const remarkNumber = row.remarkChecked && row.remarkPrefix && row.remarkSuffix
          ? `${row.remarkPrefix.toUpperCase()}-${row.remarkSuffix.toUpperCase()}` : undefined
        // 出货备注校验（同一产品只查询一次）。2026-09-18 起分店也各有自己的备注编号，
        // 所以不再限定中央，一律按当前页面的系统查
        if (isOutgoing && row.productName) {
          const codes = await codesOf(row.productName)
          if (codes.length > 0) {
            if (!remarkNumber) {
              failedRows.push({ key: row.key, msg: `货品 [${row.productName}] 有备注编码在库，出货时请填写备注编号` }); continue
            }
            if (!codes.includes(remarkNumber)) {
              failedRows.push({ key: row.key, msg: `备注编号 [${remarkNumber}] 不在库中` }); continue
            }
          }
        }
        const created = await createStockInout({
          date: row.date || undefined,
          time: new Date().toTimeString().slice(0, 5), // 对齐旧系统：保存时取当前时间（time 非空）
          productName: row.productName, codeNumber: row.codeNumber || undefined,
          inQuantity: inQ || undefined,
          outQuantity: outQ || undefined,
          specification: row.specification || undefined,
          price: row.price !== '' ? Number(row.price) : undefined,
          receiver: row.receiver || undefined, remark: row.remark || undefined, type: row.type || undefined,
          productRemarkChecked: row.remarkChecked,
          remarkNumber,
          // 进货 + 勾选备注 → 由后端自动生成编号（对齐旧系统 needGenerateCode）
          needGenerateCode: isIncoming && row.remarkChecked && !remarkNumber ? true : undefined,
          prefix: isIncoming && row.remarkChecked ? (row.remarkPrefix || computePrefix(row.productName)) : undefined,
          targetSystem: system === 'central' ? (row.target || undefined) : system,
          createdBy: currentUser || undefined,
        }, system === 'central' ? 'central' : system)
        if (created?.id) savedIds.push(Number(created.id))
        savedKeys.push(row.key)
        } catch (e: any) {
          // 单行失败（库存不足、网络…）不影响其余行
          failedRows.push({ key: row.key, msg: e?.response?.data?.message || e?.message || '保存失败' })
        }
      }
      // 只摘掉成功保存的行；失败的行留在表单里，重试时不会重复写已成功的（库存翻倍）
      setNewRows(prev => prev.filter(r => !savedKeys.includes(r.key)))
      const items = await load(page)
      setTimeout(() => {
        if (savedIds.length) {
          const idx = items.findIndex((r: StockInout) => savedIds.includes(Number(r.id)))
          if (idx >= 0) {
            // 变高虚拟滚动：用前缀和定位真实行顶；非虚拟模式维持旧近似
            const rh = rowPrefixRef.current
            const rowTop = rh && rh.prefix.length > idx ? rh.prefix[idx] : idx * ROW_HEIGHT
            const top = Math.max(0, rowTop - 60)
            if (scrollRef.current) scrollRef.current.scrollTop = top
            setScrollTop(top)
            flash(String(savedIds[0]))
          }
        }
      }, 100)
      if (failedRows.length === 0) showMsg(`成功保存 ${savedKeys.length} 条记录`)
      else showMsg(`已保存 ${savedKeys.length} 条，${failedRows.length} 条失败（${failedRows[0].msg}），失败的行仍留在表单里可重试`, 'error', 8000)
    } catch (e: any) { showMsg(e?.response?.data?.message || e?.message || '保存失败', 'error') }
    finally { savingRef.current = false; setSaving(false) }
  }
  const removeNew = (key: string) => setNewRows(prev => prev.filter(r => r.key !== key))

  // ---- 编辑（支持多行同时编辑：每行独立草稿/价格选项） ----
  const cancelEdit = (id: number) => {
    setEditingIds(prev => { const n = new Set(prev); n.delete(id); return n })
    setEditDrafts(prev => { const n = { ...prev }; delete n[id]; return n })
    setEditPriceOptions(prev => { const n = { ...prev }; delete n[id]; return n })
  }
  const startEdit = (r: StockInout) => {
    const id = Number(r.id)
    if (editingIds.has(id)) return // 已在编辑中
    const isOut = parseFloat(String(r.outQuantity ?? 0)) > 0
    const draft: Record<string, string> = {
      date: String(r.date || ''), time: String(r.time || ''), codeNumber: String(r.codeNumber || ''), productName: String(r.productName || ''),
      inQuantity: String(r.inQuantity ?? ''), outQuantity: String(r.outQuantity ?? ''), specification: String(r.specification || ''),
      price: String(r.price ?? ''), receiver: String(r.receiver || ''), remark: String(r.remark || ''), type: String(r.type || ''),
      targetSystem: String(r.targetSystem || ''), remarkNumber: String(r.remarkNumber || ''), productRemarkChecked: r.productRemarkChecked ? '1' : '0',
      // 出库行先按批量价格模式，价格选项加载后按是否匹配修正（匹配→batch 下拉；否则→manual 输入框显示手输价）
      priceMode: isOut ? 'batch' : 'manual',
    }
    setEditingIds(prev => new Set(prev).add(id))
    setEditDrafts(prev => ({ ...prev, [id]: draft }))
    // 编辑模式下出库：加载 HIFO 价格批次（对齐 createNewRowPriceSelectWithStock）
    if (isOut && r.productName) {
      getPriceStock(r.productName, r.codeNumber || undefined, 1, system)
        .then((list) => {
          const l = list || []
          setEditPriceOptions(prev => ({ ...prev, [id]: l }))
          setEditDrafts(prev => ({ ...prev, [id]: { ...prev[id], priceMode: l.some(p => parseFloat(String(p.price)) === parseFloat(String(prev[id].price))) ? 'batch' : 'manual' } }))
        })
        .catch(() => setEditPriceOptions(prev => ({ ...prev, [id]: [] })))
    } else {
      setEditPriceOptions(prev => ({ ...prev, [id]: [] }))
    }
  }
  /** 保存单行编辑（无防连点守卫，供 saveEdit / saveAllEdits 调用） */
  const doSaveEdit = async (id: number) => {
    const editDraft = editDrafts[id]
    if (!editDraft) return
    try {
      const outQ = parseFloat(editDraft.outQuantity || '0') || 0
      // 数量不能是负数（新增行早有此校验，编辑行之前漏了：进 -5 会让总库存变负，出 -5 会凭空多出库存）
      if (outQ < 0 || (parseFloat(editDraft.inQuantity || '0') || 0) < 0) {
        showMsg('进货/出货数量不能是负数', 'error'); return
      }
      // 验证单价：不能为空且不能小于0（对齐旧系统；0 合法，RM0 需要记录）
      const editPriceStr = (editDraft.price ?? '').toString().trim()
      if (editPriceStr === '' || isNaN(parseFloat(editPriceStr)) || parseFloat(editPriceStr) < 0) {
        showMsg('单价不能为空且不能小于0', 'error'); return
      }
      // 货品备注校验（对齐旧系统 saveRecord：勾选货品备注时必须填写备注编号）
      // 放宽：进货记录编辑补勾选（当初漏勾/漏填）时编号留空 → 传 needGenerateCode 由后端自动生码
      // 编号展示拆为 前缀-后缀，仅前缀无后缀（如 "AB-"）视为待自动生成
      const rnRaw = (editDraft.remarkNumber || '').trim()
      const dashIdx = rnRaw.indexOf('-')
      const suffixPart = dashIdx >= 0 ? rnRaw.slice(dashIdx + 1).trim() : rnRaw
      const editIsIncoming = (parseFloat(editDraft.inQuantity || '0') || 0) > 0
      const needGenCode = editIsIncoming && editDraft.productRemarkChecked === '1' && !suffixPart
      if (editDraft.productRemarkChecked === '1' && !suffixPart && !needGenCode) {
        showMsg('货品备注已勾选时，请填写完整备注编号（前缀-编号）', 'error'); return
      }
      // 原记录的备注编号（用于判断是否保持原编号；保持时跳过「在库」校验——
      // 该编号可能已被本记录自身消耗，对齐后端 updateInout 与旧系统编辑行为）
      const origRow = rows.find(r => Number(r.id) === id)
      const origRemark = origRow ? String(origRow.remarkNumber || '').trim().toUpperCase() : ''
      // 出货备注校验（2026-09-18 起分店也各有编号，不再限定中央）
      if (outQ > 0 && editDraft.productName) {
        const codes = await getRemarkCodes(editDraft.productName, system)
        const rn = (editDraft.remarkNumber || '').trim().toUpperCase()
        if ((codes || []).length > 0) {
          if (!rn) {
            // 编号为空：原记录已有编号则保留（不拦截）；否则要求填写
            if (!origRemark) {
              showMsg(`货品 [${editDraft.productName}] 有备注编码在库，出货时请填写备注编号`, 'error'); return
            }
          } else if (rn !== origRemark && !codes.includes(rn)) {
            showMsg(`备注编号 [${rn}] 不在库中，有效编号：${codes.slice(0, 5).join(', ')}`, 'error'); return
          }
        }
      }
      // ====== 数量/存在性/目标单位校验（对齐旧系统 saveRecord）======
      const inQ = parseFloat(editDraft.inQuantity || '0') || 0
      if (inQ < 0 || outQ < 0) { showMsg('数量不能为负数', 'error'); return }
      if (inQ <= 0 && outQ <= 0) { showMsg('进货或出货数量必须至少填入一项大于 0', 'error'); return }
      if (editDraft.productName && productOptions.length > 0 && !productOptions.some(o => o.value === editDraft.productName)) {
        showMsg('货品名称不存在，请从下拉列表中选择有效的货品', 'error'); return
      }
      if (editDraft.codeNumber && codeOptions.length > 0 && !codeOptions.some(o => o.value === editDraft.codeNumber)) {
        showMsg('货品编号不存在，请从下拉列表中选择有效的编号', 'error'); return
      }
      if (outQ > 0 && system === 'central' && !(editDraft.targetSystem || '').trim()) {
        showMsg('当有出库数量时，请选择目标系统（J1、J2或J3）', 'error'); return
      }
      // 编辑出货库存校验（对齐旧系统 saveRecord）：可用库存 = 现有库存 + 原本该记录的出库数量
      // （仅当货品名称和价格都未变时才归还原出库数量；RM0 单价出货跳过校验，对齐旧系统）
      if (outQ > 0 && parseFloat(editDraft.price) > 0 && editDraft.productName) {
        try {
          const batches = await getPriceBatches(editDraft.productName, editDraft.codeNumber || undefined, system)
          const totalStock = (batches || []).reduce((s, b) => s + b.available_stock, 0)
          const sameProductPrice = !!origRow && origRow.productName === editDraft.productName
            && parseFloat(String(origRow.price ?? 0)) === parseFloat(editDraft.price)
          const actualAvailable = totalStock + (sameProductPrice ? (parseFloat(String(origRow!.outQuantity ?? 0)) || 0) : 0)
          if (outQ > actualAvailable) {
            showMsg(['j1', 'j2', 'j3'].includes(system)
              ? '库存显示不足'
              : `库存不足！当前可用库存 (修改前): ${actualAvailable}，请求修改为出库: ${outQ}`, 'error'); return
          }
        } catch { /* 库存查询失败不拦截保存，避免误拦 */ }
      }
      await updateStockInout(id, {
        date: editDraft.date || undefined,
        time: editDraft.time || new Date().toTimeString().slice(0, 5), // time 非空（jXstockedit_data 表 time NOT NULL）
        codeNumber: editDraft.codeNumber || undefined,
        productName: editDraft.productName, inQuantity: editDraft.inQuantity !== '' ? Number(editDraft.inQuantity) : undefined,
        outQuantity: editDraft.outQuantity !== '' ? Number(editDraft.outQuantity) : undefined,
        specification: editDraft.specification || undefined, price: editDraft.price !== '' ? Number(editDraft.price) : undefined,
        receiver: editDraft.receiver || undefined, remark: editDraft.remark || undefined,
        type: editDraft.type || undefined, remarkNumber: needGenCode ? undefined : (editDraft.remarkNumber || undefined),
        needGenerateCode: needGenCode || undefined,
        // 出货可改目标单位；进货/无出货 → 锁死中央（对齐新行与旧系统）
        targetSystem: outQ > 0 ? (editDraft.targetSystem || undefined) : 'central',
        productRemarkChecked: editDraft.productRemarkChecked === '1',
      }, system === 'central' ? undefined : system)
      setEditingIds(prev => { const n = new Set(prev); n.delete(id); return n })
      setEditDrafts(prev => { const n = { ...prev }; delete n[id]; return n })
      setEditPriceOptions(prev => { const n = { ...prev }; delete n[id]; return n })
      load(page); showMsg('记录更新成功')
    } catch (e: any) { showMsg(e?.response?.data?.message || e?.message || '保存失败', 'error') }
  }
  /** 保存单行（带防连点守卫，供行内保存按钮使用） */
  const saveEdit = async (id: number) => {
    if (savingRef.current) return
    if (!editDrafts[id]) return
    savingRef.current = true
    setSaving(true)
    try { await doSaveEdit(id) } finally { savingRef.current = false; setSaving(false) }
  }
  /** 保存全部编辑中行（Ctrl+S，逐行调用；任一行校验失败只拦截该行，不影响其他行） */
  const saveAllEdits = async () => {
    if (savingRef.current || editingIds.size === 0) return
    savingRef.current = true
    setSaving(true)
    try { for (const id of Array.from(editingIds)) await doSaveEdit(id) } finally { savingRef.current = false; setSaving(false) }
  }

  // ---------- 未保存数据的离开拦截（新增行 / 编辑中行） ----------
  const unsavedCount = () => newRows.length + editingIds.size
  const unsavedRef = useRef(0)
  unsavedRef.current = unsavedCount()
  const blocker = useBlocker(({ currentLocation, nextLocation }) =>
    unsavedRef.current > 0 &&
    (nextLocation.pathname + nextLocation.search) !== (currentLocation.pathname + currentLocation.search))
  useEffect(() => {
    if (blocker.state !== 'blocked') return
    if (saving) return                                   // 正在保存：等保存结束再判断
    if (unsavedRef.current === 0) { blocker.proceed(); return }
    setAskOpen(true)
  }, [blocker.state, saving])
  useEffect(() => {
    const h = (e: BeforeUnloadEvent) => {
      if (unsavedRef.current === 0) return
      e.preventDefault()
      e.returnValue = ''
    }
    window.addEventListener('beforeunload', h)
    return () => window.removeEventListener('beforeunload', h)
  }, [])
  const askKeep = () => { setAskOpen(false); if (blocker.state === 'blocked') blocker.reset() }
  const askSaveThenGo = async () => {
    setAskOpen(false)
    if (editingIds.size > 0) await saveAllEdits()
    if (newRows.length > 0) await saveNewRows()
    // 存完才放行；还有失败的行留在表单里，就留在本页
    if (unsavedRef.current === 0 && blocker.state === 'blocked') blocker.proceed()
    else if (blocker.state === 'blocked') blocker.reset()
  }
  // 删除按钮对所有人显示（2026-12-11 用户定稿），被锁定的人点了只提示、不弹 PIN；后端同样拒绝
  const denyDelete = () => {
    if (canDelete) return false
    showMsg('你的删除已被锁定（PIN 连续输错 3 次），请联系人事部在「权限设定 → 库存 → 进出货」解锁', 'error')
    return true
  }
  // 删除前输 PIN（代替原来的 window.confirm）；验证通过后才真正调删除接口
  const remove = (r: StockInout) => {
    if (denyDelete()) return
    setPinAsk({
      title: `删除记录：${r.productName}（${r.date}）`,
      run: async (token) => {
        try {
          await deleteStockInout(Number(r.id), token, system === 'central' ? undefined : system)
          load(page); showMsg('已删除')
          showUndoBar([Number(r.id)])
        } catch { showMsg('删除失败', 'error') }
      },
    })
  }

  // ---- 删除撤销（对齐旧系统 undoDelete / showUndoBar：删除后 10 秒内可撤销） ----
  const hideUndoBar = () => {
    if (undoTimer.current) { clearTimeout(undoTimer.current); undoTimer.current = null }
    setUndo(null)
  }
  const showUndoBar = (ids: number[]) => {
    if (!ids.length) return
    setUndo({ ids, count: ids.length })
    if (undoTimer.current) clearTimeout(undoTimer.current)
    undoTimer.current = window.setTimeout(() => setUndo(null), 10000)
  }
  const undoDelete = async () => {
    if (!undo || undo.ids.length === 0) return
    try {
      await restoreStockInout(undo.ids, system === 'central' ? undefined : system)
      hideUndoBar()
      load(page)
      showMsg(`已撤销删除 ${undo.count} 条记录`)
    } catch { showMsg('撤销失败', 'error') }
  }

  // ---- 批量删除 ----
  const toggleBatch = () => {
    if (!batchMode && denyDelete()) return
    setBatchMode(!batchMode); setSelected(new Set())
  }

  // ---- 货品进出货统计（弹窗）：货品名 100% 精确匹配（对齐 kunzztest 货品统计做法） ----
  const openCheck = () => {
    setCheckForm({ name: '', start: dateRange.start || fmtDate(new Date()), end: dateRange.end || fmtDate(new Date()) })
    setCheckResult(null)
    setCheckOpen(true)
  }
  const doCheck = async () => {
    const name = (checkForm.name || '').trim()
    if (!name) { showMsg('请输入货品名称', 'error'); return }
    if (!checkForm.start || !checkForm.end) { showMsg('请选择开始和结束日期', 'error'); return }
    if (checkForm.start > checkForm.end) { showMsg('开始日期不能晚于结束日期', 'error'); return }
    setCheckLoading(true)
    try {
      const r = await checkStockInout({
        productName: name,
        startDate: checkForm.start,
        endDate: checkForm.end,
        system: system === 'central' ? 'central' : system,
      })
      setCheckResult(r)
    } catch (e: any) { showMsg(e?.response?.data?.message || e?.message || '查询失败', 'error') }
    setCheckLoading(false)
  }
  // 批量删除只输一次 PIN：令牌 3 分钟内对本人有效，循环里复用
  const confirmBatchDelete = () => {
    if (selected.size === 0 || denyDelete()) return
    const ids = [...selected]
    setPinAsk({
      title: `删除选中的 ${ids.length} 条记录`,
      run: async (token) => {
        const done: number[] = []
        try {
          for (const id of ids) {
            await deleteStockInout(id, token, system === 'central' ? undefined : system)
            done.push(id)
          }
          setBatchMode(false); setSelected(new Set())
          showMsg(`已删除 ${ids.length} 条记录`)
        } catch {
          showMsg(done.length ? `删除到第 ${done.length + 1} 条时失败，已删除 ${done.length} 条` : '批量删除失败', 'error')
        }
        load(page)
        showUndoBar(done)
      },
    })
  }

  // ---- 导出（对齐 export-modal） ----
  const openExport = () => {
    const t = fmtDate(new Date())
    setExportForm({ start: t, end: t, system: system === 'central' ? '' : system, invoiceDate: t, invoiceSuffix: '', includeIn: true, includeOut: true })
    setExportOpen(true)
  }
  const doExport = async () => {
    // 兼容 DD/MM/YYYY 与 YYYY-MM-DD 两种格式（openExport 默认填 YYYY-MM-DD）
    const dmy = (v: string) => {
      const s = v.trim()
      const m1 = s.match(/^(\d{2})\/(\d{2})\/(\d{4})$/) // DD/MM/YYYY
      if (m1) return `${m1[3]}-${m1[2]}-${m1[1]}`
      const m2 = s.match(/^(\d{4})-(\d{2})-(\d{2})$/) // YYYY-MM-DD
      if (m2) return `${m2[1]}-${m2[2]}-${m2[3]}`
      return ''
    }
    if (!exportForm.start || !exportForm.end) { showMsg('请选择开始和结束日期', 'error'); return }
    if (system === 'central' && !exportForm.system) { showMsg('请选择店面', 'error'); return }
    if (system === 'central' && !/^\d{3}$/.test(exportForm.invoiceSuffix)) {
      showMsg('发票号码后三位必填（三位数字，如 001）', 'error'); return
    }
    const sd = dmy(exportForm.start)
    const ed = dmy(exportForm.end)
    if (!sd || !ed) { showMsg('请选择开始和结束日期', 'error'); return }
    try {
      if (system === 'central') {
        // 中央 → invoice PDF（对齐旧系统 confirmExport：出库数据 + 发票模板）
        const target = exportForm.system
        if (!(window as any).PDFLib) { showMsg('PDF 库未加载', 'error'); return }
        const invoiceNumber = generateInvoiceNumber(target, exportForm.invoiceDate || ed, exportForm.invoiceSuffix)
        const rows = await getInvoiceData(target, sd, ed)
        await generateInvoicePdf(rows as any[], sd, ed, target, invoiceNumber, exportForm.invoiceDate || ed)
      } else {
        // 分店 → PDF（对齐旧系统 export_branch_stock_excel.php 内容：jXstockinout_data 入库，8 列）
        const blob = await exportBranchExcel(system, sd, ed)
        const url = URL.createObjectURL(blob)
        const a = document.createElement('a')
        a.href = url
        a.download = system.toUpperCase() + '_stock_' + sd.replace(/-/g, '') + '_to_' + ed.replace(/-/g, '') + '.pdf'
        document.body.appendChild(a)
        a.click()
        document.body.removeChild(a)
        URL.revokeObjectURL(url)
      }
      setExportOpen(false)
      showMsg(system === 'central' ? 'PDF 发票生成成功' : 'Excel 导出成功')
    } catch { /* 拦截器已提示 */ }
  }

  // 权限锁定：配置过权限树且系统选项全空 → 整页锁定（在所有 hooks 之后提前返回，不影响原 flex 滚动结构）
  if (locked) {
    return (
      <div className="sio-root">
        <div className="container">
          <div className="sio-perm-locked">
            <i className="fas fa-lock" /> 无权限访问：权限设定已关闭全部系统（中央/J1/J2/J3）。如需使用请联系管理员开通。
          </div>
        </div>
      </div>
    )
  }

  return (
    <div className="sio-root">
      <div className="container">
        <div className="header">
          <div><h1>进出货 - {SYSTEMS.find(s => s.key === system)?.label}</h1></div>
          <div className="controls">
            <div className="mobile-selector" style={{ display: system === 'central' ? 'none' : 'inline-flex' }}>
              <a className="selector-button" href={`/mobile/records?system=${system}`}
                onClick={(e) => { e.preventDefault(); navigate(`/mobile/records?system=${system}`) }}>手机版</a>
            </div>
            <div className="view-selector">
              <button className="selector-button" onClick={() => setViewOpen(!viewOpen)}>
                <span id="current-view">进出货</span>
                <i className="fas fa-chevron-down"></i>
              </button>
              <div className={'selector-dropdown' + (viewOpen ? ' show' : '')}>
                {Object.entries(VIEW_NAMES).map(([k, v]) => (
                  <div key={k} className={'dropdown-item' + (k === 'records' ? ' active' : '')}
                    onClick={() => { setViewOpen(false); if (k === 'list') navigate('/records?system=' + system); else if (k === 'remark') navigate('/remark'); else if (k === 'product') navigate('/products'); else if (k === 'sot') navigate('/sot') }}>{v}</div>
                ))}
              </div>
            </div>
            <div className="system-selector">
              <button className="selector-button" onClick={() => setSysOpen(!sysOpen)}>
                <span id="current-system">{SYSTEMS.find(s => s.key === system)?.label}</span>
                <i className="fas fa-chevron-down"></i>
              </button>
              <div className={'selector-dropdown' + (sysOpen ? ' show' : '')}>
                {(allowedSystems == null ? SYSTEMS : SYSTEMS.filter(s => allowedSystems.includes(s.key))).map(s => (
                  <div key={s.key} className={'dropdown-item' + (s.key === system ? ' active' : '')}
                    onClick={() => {
                      setSysOpen(false); setSystem(s.key); setPage(0); setNewRows([])
                      // 同步 URL，刷新后保持所选分店（对齐旧系统 ?system=jX）
                      const base = window.location.pathname.split('?')[0]
                      window.history.replaceState(null, '', s.key === 'central' ? base : base + '?system=' + s.key)
                    }}>{s.label}</div>
                ))}
              </div>
            </div>
          </div>
        </div>

        {/* unified-header-row（对齐 stockeditall.php） */}
        <div className="unified-header-row">
          <div className="date-controls">
            <div style={{ display: 'flex', flexDirection: 'column', gap: 2 }}>
              <label className="date-label">日期范围</label>
              <div className={'date-range-picker' + (allTime ? ' all-time' : '')} ref={datePickerRef} onClick={openCalendar}>
                <i className="fas fa-calendar-alt"></i>
                <span>{allTime
                  ? '全时段（不限日期）'
                  : (dateRange.start && dateRange.end ? `${fmtCN(dateRange.start)} - ${fmtCN(dateRange.end)}` : '选择日期范围')}</span>
              </div>
            </div>
            <div style={{ display: 'flex', flexDirection: 'column', gap: 2 }}>
              <label className="date-label-with-icon"><i className="fas fa-clock" style={{ color: '#000' }} /> 快速选择</label>
              <div className="dropdown quick-dropdown">
                <button className="btn btn-secondary dropdown-toggle" onClick={() => setQuickOpen(!quickOpen)}>
                  <i className="fas fa-calendar-alt" /> {quickLabel || '时段'} <i className="fas fa-chevron-down" />
                </button>
                {quickOpen && (
                  <div className="dropdown-menu" style={{ left: 0, right: 'auto' }}>
                    {QUICK_KEYS.map((k, i) => (
                      <button key={k} className="dropdown-item" onClick={() => pickQuick(k)}>{QUICK_LABELS[i]}</button>
                    ))}
                  </div>
                )}
              </div>
            </div>
          </div>

          <div className="header-right-group">
            <div className="header-search">
              <div className={'smartSearchWrapper' + (searchExpanded ? ' expanded' : '')}
                onClick={(e) => {
                  e.stopPropagation()
                  const t = e.target as HTMLElement
                  if (t.tagName === 'INPUT') return           // 点输入框本身不切换
                  if (!searchExpanded) {
                    setSearchExpanded(true)
                    setTimeout(() => searchInputRef.current?.focus(), 50)
                  } else if (!searchInputRef.current?.value) {
                    setSearchExpanded(false)                  // 空的时候再点一下 = 收起
                  }
                }}>
                {/* 左侧图标即搜索模式切换：放大镜=模糊（含关键字全部匹配）/ 等号=精确（产品名完全等于关键字）；点击同时展开输入框 */}
                <span className="smartSearch-icon"
                  title={exactMatch ? '精确搜索：只显示产品名完全等于关键字的记录（点击切换为模糊）' : '模糊搜索：显示所有包含关键字的记录（点击切换为精确）'}
                  onClick={(e) => {
                    e.stopPropagation()
                    // 恢复原语义（2026-10-29）：图标 = 「精确 / 模糊」切换（不得被占用）
                    setExactMatch(!exactMatch); setPage(0); setSearchExpanded(true)
                    setTimeout(() => searchInputRef.current?.focus(), 50)
                  }}>
                  <i className={'fas ' + (exactMatch ? 'fa-equals' : 'fa-search')} style={{ color: exactMatch ? '#ff7b00' : '#9ca3af' }} />
                </span>
                <input ref={searchInputRef} type="text" className="smartSearch-input"
                  placeholder="搜索全部列：货品 / 编号 / 收货单位 / 规格 / 单价 / 创建人 / 日期…" value={kw}
                  title="搜索当前日期范围内的所有列（搜全时段用左侧「快速选择 → 全时段」）；按 Esc 收起"
                  onKeyDown={(e) => { if (e.key === 'Escape') setSearchExpanded(false) }}
                  onChange={(e) => onSearchInput(e.target.value)} />
              </div>
            </div>
            <button className="btn btn-success" onClick={showDateRowsModal}><i className="fas fa-plus" /> 新增记录</button>
            <button className="btn btn-secondary" onClick={openCheck} title="按货品名称统计进出货"><i className="fas fa-chart-bar" /> 货品统计</button>
            <button className="btn btn-warning" onClick={openExport}><i className="fas fa-download" /> 导出数据</button>
            <div className="batch-actions" style={{ display: 'flex', gap: 8 }}>
              {newRows.length >= 2 && (
                <button className="btn btn-primary" onClick={() => saveNewRows()} disabled={saving}>
                  {saving ? <><i className="fas fa-spinner fa-spin"></i> 保存中...</> : <><i className="fas fa-save" /> 批量保存 ({newRows.length})</>}
                </button>
              )}
              <button className={'btn ' + (batchMode ? 'btn-secondary' : 'btn-danger')} onClick={toggleBatch}>
                <i className="fas fa-trash-alt" /> {batchMode ? '取消批量' : '批量删除'}
              </button>
              {batchMode && (
                <button className="btn btn-success" disabled={selected.size === 0} onClick={confirmBatchDelete}><i className="fas fa-check" /> 确认删除 ({selected.size})</button>
              )}
              {batchMode && (
                <button className="btn btn-secondary" onClick={toggleBatch}><i className="fas fa-times" /> 取消</button>
              )}
            </div>
            <div className="header-stats">
              <span>总记录数: <span className="stat-value">{total}</span></span>
            </div>
          </div>
        </div>

        {/* 库存表格（16 列中文表头，对齐 stockeditall.php） */}
        <div className="table-container">
          <div className="table-scroll-container" ref={scrollRef} onScroll={(e) => setScrollTop((e.target as HTMLDivElement).scrollTop)}>
            <table ref={tableRef} className={'stock-table' + (useVirtual ? ' virtual-on' : '')} id="stock-table">
              {/* 全列自适应：按百分比锁列宽（不横向滚动）；小屏字体经 clamp 自动缩小 */}
              <colgroup>
                <col style={{ width: '7%' }} /><col style={{ width: '7%' }} /><col style={{ width: '11%' }} />
                <col style={{ width: '6%' }} /><col style={{ width: '6%' }} /><col style={{ width: '7%' }} />
                <col style={{ width: '6%' }} /><col style={{ width: '7%' }} /><col style={{ width: '7%' }} />
                <col style={{ width: '5%' }} /><col style={{ width: '5%' }} /><col style={{ width: '7%' }} />
                <col style={{ width: '8%' }} /><col style={{ width: '9%' }} /><col style={{ width: '4%' }} /><col style={{ width: '5%' }} />
              </colgroup>
              <thead>
                <tr>
                  <th style={{ minWidth: 100 }}>日期</th>
                  <th style={{ minWidth: 100 }}>货品编号</th>
                  <th className="product-name-col">货品</th>
                  <th style={{ minWidth: 80 }}>进货</th>
                  <th style={{ minWidth: 80 }}>出货</th>
                  <th style={{ minWidth: 100 }}>收货单位</th>
                  <th style={{ minWidth: 100 }}>规格</th>
                  <th style={{ minWidth: 100 }}>单价</th>
                  <th style={{ minWidth: 100 }}>总价</th>
                  <th style={{ minWidth: 80 }}>类型</th>
                  <th style={{ minWidth: 80 }} title="进货时若该货品在货品备注里还有编号在库，必须勾选此项（自动生成备注编号）；编号全部出完后不再强制">货品备注</th>
                  <th style={{ minWidth: 100 }}>备注编号</th>
                  <th className="receiver-col">供应商/出货人</th>
                  <th style={{ minWidth: 100 }}>备注</th>
                  <th style={{ minWidth: 60 }}>创建人</th>
                  <th style={{ minWidth: 80 }}>{batchMode ? '选择' : '操作'}</th>
                </tr>
              </thead>
              <tbody>
                {useVirtual && virtual.spacerTop > 0 && (
                  <tr className="virtual-spacer" aria-hidden="true">
                    <td colSpan={16} style={{ height: virtual.spacerTop, padding: 0, border: 'none', lineHeight: 0 }} />
                  </tr>
                )}
                {rows.slice(useVirtual ? virtual.startIdx : 0, useVirtual ? virtual.endIdx : undefined).map((r, i) => {
                  const gi = (useVirtual ? virtual.startIdx : 0) + i
                  const inQ = parseFloat(String(r.inQuantity ?? 0)) || 0
                  const outQ = parseFloat(String(r.outQuantity ?? 0)) || 0
                  const price = parseFloat(String(r.price ?? 0)) || 0
                  const totalV = (inQ - outQ) * price
                  const isEditing = editingIds.has(Number(r.id))
                  const editDraft = editDrafts[Number(r.id)] || {}
                  const rowPriceOptions = editPriceOptions[Number(r.id)] || []
                  // 编辑出库时：把当前价格数值匹配到价格下拉的某个 option（对齐旧系统 refreshEditPriceSelect）
                  const editPriceMatch = rowPriceOptions.find(p => parseFloat(String(p.price)) === parseFloat(String(editDraft.price)))
                  const editPriceValue = editPriceMatch ? editPriceMatch.price : editDraft.price
                  const patchEdit = (patch: Record<string, string>) => setEditDrafts(prev => ({ ...prev, [Number(r.id)]: { ...prev[Number(r.id)], ...patch } }))
                  return (
                    <tr key={r.id} data-row-id={r.id} data-vi={useVirtual ? gi : undefined} className={(isEditing ? 'editing-row' : '') + (isHl(r) ? ' highlight-flash' : '')}>
                      <td>{isEditing ? <DateField compact className="table-input" value={editDraft.date || ''} onChange={(iso) => patchEdit({ date: iso })} /> : fmtDayAbbr(r.date)}</td>
                      <td>{isEditing
                        ? <Combobox options={codeOptions} value={editDraft.codeNumber || ''} onChange={(v) => patchEdit({ codeNumber: v })} onSelect={(v) => onEditPickCode(Number(r.id), v)} style={{ width: '100%', minWidth: 0 }} />
                        : (r.codeNumber || '-')}</td>
                      <td className="product-name-cell">{isEditing
                        ? <Combobox className="product-combo" options={productOptions} value={editDraft.productName || ''} onChange={(v) => patchEdit({ productName: v })} onSelect={(v, o) => onEditPickProduct(Number(r.id), v, (o as any)?.code)} style={{ width: '100%', minWidth: 0 }} />
                        : <b>{r.productName}</b>}</td>
                      <td>{isEditing
                        ? <input type="number" className="table-input" min={0} step="0.001" value={editDraft.inQuantity || ''}
                            disabled={parseFloat(editDraft.outQuantity || '0') > 0} /* 对齐旧系统 enforceQuantityMutex */
                            onChange={(e) => handleEditInQty(Number(r.id), e.target.value)} />
                        : <span style={{ color: inQ > 0 ? '#10b981' : '#6b7280', fontWeight: inQ > 0 ? 600 : 400 }}>{fmtNum(inQ)}</span>}</td>
                      <td>{isEditing
                        ? <input type="number" className="table-input" min={0} step="0.001" value={editDraft.outQuantity || ''}
                            disabled={parseFloat(editDraft.inQuantity || '0') > 0} /* 对齐旧系统 enforceQuantityMutex */
                            onChange={(e) => handleEditOutQty(Number(r.id), e.target.value)} />
                        : <span className={outQ > 0 ? 'negative-value' : ''}>{outQ > 0 ? fmtNum(outQ) : fmtNum(0)}</span>}</td>
                      <td>{isEditing
                        ? (system === 'central' ? (
                            <select className="table-select" value={parseFloat(editDraft.outQuantity || '0') > 0 ? (editDraft.targetSystem || '') : 'central'}
                              disabled={parseFloat(editDraft.outQuantity || '0') <= 0}
                              onChange={(e) => patchEdit({ targetSystem: e.target.value })}>
                              <option value="">请选择</option>
                              <option value="j1">J1</option><option value="j2">J2</option><option value="j3">J3</option><option value="central">中央</option>
                            </select>
                          ) : <span>{system.toUpperCase()}</span>)
                        : (r.targetSystem ? r.targetSystem.toUpperCase() : '-')}</td>
                      <td>{isEditing
                        ? <select className="table-select" value={editDraft.specification || ''} onChange={(e) => patchEdit({ specification: e.target.value })}>
                            <option value="">-</option>{SPEC_OPTIONS.map(o => <option key={o} value={o}>{o}</option>)}
                          </select>
                        : (r.specification || '-')}</td>
                      <td>
                        <div className="currency-display">
                          <span className="currency-symbol">RM</span>
                          {isEditing && parseFloat(editDraft.outQuantity || '0') > 0 && parseFloat(editDraft.inQuantity || '0') === 0 ? (
                            <select className="table-select" style={{ width: '100%' }} value={editPriceValue}
                              onChange={(e) => patchEdit({ price: e.target.value, priceMode: 'batch' })}>
                              {/* 出货只能按库存批次价格出（已删「手动输入价格」）；原记录价格不在批次里（已被本记录吃光）时保留为一个选项 */}
                              <option value="">{rowPriceOptions.length || editPriceMatch ? '请选择价格' : '暂无库存价格'}</option>
                              {!editPriceMatch && String(editDraft.price ?? '').trim() !== '' && (
                                <option value={editDraft.price}>{Number(editDraft.price).toFixed(3)} (原记录价格)</option>
                              )}
                              {rowPriceOptions.map(p => {
                                const enough = (parseFloat(editDraft.outQuantity || '0') || 0) <= 0 || p.available_stock >= (parseFloat(editDraft.outQuantity || '0') || 0)
                                return <option key={p.price} value={p.price}>{Number(p.price).toFixed(3)} (库存:{p.available_stock}{enough ? '' : ', 不足'})</option>
                              })}
                            </select>
                          ) : isEditing ? (
                            <div style={{ display: 'flex', alignItems: 'center', gap: 4, minWidth: 0, flexWrap: 'wrap', rowGap: 2 }}>
                              <input type="number" className="table-input" style={{ flex: '1 1 auto', width: 60, minWidth: 0 }} step="0.00001" value={editDraft.price || ''} onFocus={selectAllOnFocus} onChange={(e) => patchEdit({ price: e.target.value, priceMode: 'manual' })} />
                            </div>
                          ) : (
                            <span className="currency-amount">{renderPriceRawTip(r.price)}</span>
                          )}
                        </div>
                      </td>
                      <td className={'calculated-cell ' + (totalV < 0 ? 'negative-value negative-parentheses' : '')}>
                        <div className={'currency-display' + (totalV < 0 ? ' negative-value negative-parentheses' : '')}>
                          <span className="currency-symbol">RM</span>
                          <span className="currency-amount">{fmtMoney(Math.abs(totalV))}</span>
                        </div>
                      </td>
                      <td className="type-cell">{isEditing
                        ? <select className="table-select" value={editDraft.type || ''} onChange={(e) => patchEdit({ type: e.target.value })}>
                            <option value="">-</option>{TYPE_OPTIONS.map(o => <option key={o} value={o}>{o}</option>)}
                          </select>
                        : typeLabel(r.type)}</td>
                      <td>{isEditing
                        ? <input type="checkbox" className="remark-checkbox" checked={editDraft.productRemarkChecked === '1'} onChange={(e) => patchEdit({ productRemarkChecked: e.target.checked ? '1' : '0', remarkNumber: e.target.checked && !(editDraft.remarkNumber || '').trim() ? computePrefix(editDraft.productName || '') + '-' : editDraft.remarkNumber })} />
                        : <input type="checkbox" className="remark-checkbox" checked={!!r.productRemarkChecked} disabled />}</td>
                      <td>{isEditing ? (() => {
                        // 对齐新增行展示：前缀-编号 组合框；纯进货编号禁用（placeholder 自动），由后端生码；出货可手填
                        const rn = editDraft.remarkNumber || ''
                        const dash = rn.indexOf('-')
                        const pre = dash > 0 ? rn.slice(0, dash) : rn
                        const suf = dash > 0 ? rn.slice(dash + 1) : ''
                        const checked = editDraft.productRemarkChecked === '1'
                        const hasOut = parseFloat(editDraft.outQuantity || '0') > 0
                        const pickKey = 'edit-' + r.id
                        return (
                          <div style={{ position: 'relative' }}>
                            <div style={{ display: 'flex', alignItems: 'center', border: '1px solid #d1d5db', borderRadius: 6, background: '#fff', overflow: 'hidden', opacity: checked ? 1 : 0.5 }}>
                              <input className="table-input" style={{ width: 30, textAlign: 'center', border: 'none' }} placeholder="前缀" disabled={!checked}
                                value={pre} onChange={(e) => patchEdit({ remarkNumber: e.target.value.toUpperCase() + '-' + suf })} />
                              <span style={{ color: '#6b7280', fontWeight: 700 }}>-</span>
                              <input className="table-input remark-code-input" style={{ flex: '1 1 44px', minWidth: 30, textAlign: 'center', border: 'none', color: checked && !hasOut ? '#9ca3af' : undefined }}
                                placeholder={checked && !hasOut ? '自动' : '编号'}
                                disabled={!checked || !hasOut}
                                title="点这里可选择在库备注编号（含剩余量），也可直接输入"
                                onMouseDown={(e) => {
                                  if (remarkPickFor !== pickKey) openRemarkPicker(pickKey, editDraft.productName || '', e.currentTarget)
                                }}
                                onPointerDown={(e) => {
                                  if (e.pointerType !== 'mouse' && remarkPickFor !== pickKey) openRemarkPicker(pickKey, editDraft.productName || '', e.currentTarget)
                                }}
                                value={suf} onChange={(e) => { patchEdit({ remarkNumber: pre + '-' + e.target.value.toUpperCase() }); setRemarkPickFor(null) }} />
                            </div>
                            {renderRemarkPicker(pickKey, (rn) => patchEdit({ remarkNumber: rn.toUpperCase() }), suf)}
                          </div>
                        )
                      })() : (r.remarkNumber || '-')}</td>
                      <td>{isEditing
                        ? <Combobox options={shipperOptions} value={editDraft.receiver || ''} onChange={(v) => patchEdit({ receiver: v })}
                            disabled={parseFloat(editDraft.inQuantity || '0') > 0} style={{ width: '100%', minWidth: 0 }} />
                        : (r.receiver || '-')}</td>
                      <td>{isEditing ? <input className="table-input" value={editDraft.remark || ''} onChange={(e) => patchEdit({ remark: e.target.value })} /> : (r.remark || '-')}</td>
                      <td className="created-user" title={creatorTip(r)}>{nickOf(r.createdBy)}</td>
                      <td>
                        {batchMode ? (
                          <input type="checkbox" className="batch-select-checkbox"
                            checked={selected.has(Number(r.id))}
                            onChange={(e) => {
                              const s = new Set(selected)
                              if (e.target.checked) s.add(Number(r.id)); else s.delete(Number(r.id))
                              setSelected(s)
                            }} />
                        ) : isEditing ? (
                          <>
                            <button className="action-btn save-btn" onClick={() => saveEdit(Number(r.id))} title={saving ? '保存中...' : '保存'} disabled={saving}><i className={'fas ' + (saving ? 'fa-spinner fa-spin' : 'fa-save')} /></button>
                            <button className="action-btn delete-btn" onClick={() => cancelEdit(Number(r.id))} title="取消"><i className="fas fa-times" /></button>
                          </>
                        ) : (
                          <>
                            <button className="action-btn edit-btn" onClick={() => startEdit(r)} title="编辑"><i className="fas fa-edit" /></button>
                            <button className="action-btn delete-btn" onClick={() => remove(r)} title="删除（需输入 PIN）"><i className="fas fa-trash" /></button>
                          </>
                        )}
                      </td>
                    </tr>
                  )
                })}
                {useVirtual && virtual.spacerBottom > 0 && (
                  <tr className="virtual-spacer" aria-hidden="true">
                    <td colSpan={16} style={{ height: virtual.spacerBottom, padding: 0, border: 'none', lineHeight: 0 }} />
                  </tr>
                )}
                {/* 行内新增（对齐 addNewRowWithDate）：始终追加到表格底部 */}
                {!batchMode && newRows.map((nr) => (
<tr key={nr.key} className="new-row" data-key={nr.key}>
                    <td><DateField compact className="table-input" value={nr.date} onChange={(iso) => patchNew(nr.key, { date: iso })} /></td>
                    <td><Combobox options={codeOptions} value={nr.codeNumber} placeholder="编号"
                      onChange={(v) => patchNew(nr.key, { codeNumber: v })}
                      onSelect={(v) => onPickCode(nr.key, v)} /></td>
                    <td><Combobox className="product-combo" options={productOptions} value={nr.productName} placeholder="货品"
                      onChange={(v) => patchNew(nr.key, { productName: v })}
                      onSelect={(v, o) => onPickProduct(nr.key, v, (o as any)?.code)} /></td>
                    <td><input type="number" className="table-input" min={0} step="0.001" placeholder="0" value={nr.inQty}
                      disabled={parseFloat(nr.outQty) > 0} /* 对齐旧系统 enforceQuantityMutex：出>0 时禁用进货 */
                      onChange={(e) => handleInQty(nr.key, e.target.value)} /></td>
                    <td><input type="number" className="table-input out-qty" min={0} step="0.001" placeholder="0" value={nr.outQty}
                      disabled={parseFloat(nr.inQty) > 0} /* 对齐旧系统 enforceQuantityMutex：进>0 时禁用出货 */
                      onChange={(e) => handleOutQty(nr.key, e.target.value)} /></td>
                    <td>
                      {system === 'central' ? (
                        <select className="table-select" value={nr.target}
                          disabled={parseFloat(nr.outQty) <= 0}
                          onChange={(e) => patchNew(nr.key, { target: e.target.value })}>
                          <option value="">请选择</option>
                          <option value="j1">J1</option><option value="j2">J2</option><option value="j3">J3</option><option value="central">中央</option>
                        </select>
                      ) : <span>{system.toUpperCase()}</span>}
                    </td>
                    <td>
                      <select className="table-select" value={nr.specification} onChange={(e) => patchNew(nr.key, { specification: e.target.value })}>
                        <option value="">请选择规格</option>{SPEC_OPTIONS.map(o => <option key={o} value={o}>{o}</option>)}
                      </select>
                    </td>
                    <td>
                      <div className="currency-display">
                        <span className="currency-symbol">RM</span>
                        {/* HIFO：出货量跨多个价格层时给出拆行按钮（点它才拆，不擅自改写已填数量） */}
                        {(nr.hifoTiers || 0) > 1 && (
                          <button type="button" className="hifo-split-btn"
                            title={`本次出货 ${nr.hifoSplitQty} 跨 ${nr.hifoTiers} 个价格层，按 HIFO 从最高价逐层扣`}
                            onClick={() => applyHifoSplit(nr.key, nr.hifoSplitQty || nr.outQty, nr.productName, nr.codeNumber || undefined)}>
                            <i className="fas fa-layer-group" /> HIFO 拆 {nr.hifoTiers} 行
                          </button>
                        )}
                        {nr.productName && parseFloat(nr.outQty) > 0 ? (
                          <select className="table-select" style={{ width: '100%' }} value={nr.price}
                            disabled={!(nr.stockOptions || []).length}
                            onChange={(e) => patchNew(nr.key, { price: e.target.value, priceMode: 'batch' })}>
                            {/* 出货只能按库存批次价格出（已删「手动输入价格」，防止库存被倒扣）；无库存 → 「暂无库存价格」且不可选 */}
                            <option value="">{(nr.stockOptions || []).length ? '请选择价格' : '暂无库存价格'}</option>
                            {(nr.stockOptions || []).map(p => {
                              const enough = (parseFloat(nr.outQty) || 0) <= 0 || p.available_stock >= (parseFloat(nr.outQty) || 0)
                              return <option key={p.price} value={p.price}>{Number(p.price).toFixed(3)} (库存:{p.available_stock}{enough ? '' : ', 不足'})</option>
                            })}
                          </select>
                        ) : (
                          <div style={{ display: 'flex', alignItems: 'center', gap: 4, minWidth: 0, flexWrap: 'wrap', rowGap: 2 }}>
                            <input type="number" className="table-input" style={{ flex: '1 1 auto', width: 50, minWidth: 0 }} step="0.00001" placeholder="必填" onFocus={selectAllOnFocus}
                              value={nr.price} onChange={(e) => patchNew(nr.key, { price: e.target.value, priceMode: 'manual' })} />
                          </div>
                        )}
                      </div>
                    </td>
                    <td className="calculated-cell">
                      <div className="currency-display">
                        <span className="currency-symbol">RM</span>
                        <span className="currency-amount">{fmtMoney(Math.abs(((parseFloat(nr.inQty) || 0) - (parseFloat(nr.outQty) || 0)) * (parseFloat(nr.price) || 0)))}</span>
                      </div>
                    </td>
                    <td>
                      <select className="table-select" value={nr.type} disabled={system === 'central'}
                        onChange={(e) => patchNew(nr.key, { type: e.target.value })}>
                        <option value="">请选择类型</option>{TYPE_OPTIONS.map(o => <option key={o} value={o}>{o}</option>)}
                      </select>
                    </td>
                    <td style={remarkHintKeys.includes(nr.key) ? { background: '#fee2e2', boxShadow: 'inset 0 0 0 2px #dc2626', borderRadius: 6 } : undefined}
                      title={remarkHintKeys.includes(nr.key) ? '该货品在「货品备注」里还有编号在库，进货时必须勾选「货品备注」' : undefined}>
                      <input type="checkbox" className="remark-checkbox" checked={nr.remarkChecked}
                        onChange={(e) => patchNew(nr.key, { remarkChecked: e.target.checked, remarkPrefix: e.target.checked ? nr.remarkPrefix || computePrefix(nr.productName) : '' })} /></td>
                    <td>
                      <div style={{ position: 'relative' }}>
                        <div style={{ display: 'flex', alignItems: 'center', border: '1px solid #d1d5db', borderRadius: 6, background: '#fff', overflow: 'hidden', opacity: nr.remarkChecked ? 1 : 0.5 }}>
                          <input className="table-input" style={{ width: 30, textAlign: 'center', border: 'none' }} placeholder="前缀" disabled={!nr.remarkChecked}
                            value={nr.remarkPrefix} onChange={(e) => patchNew(nr.key, { remarkPrefix: e.target.value.toUpperCase() })} />
                          <span style={{ color: '#6b7280', fontWeight: 700 }}>-</span>
                          {/* 对齐旧系统：进货时编号由后端自动生成（输入框禁用），出货时手动填写；
                              出货时点这个框即弹出「在库编号 + 剩余量」清单（无需额外的箭头按钮，避免挤占宽度/影响美观） */}
                          <input className="table-input remark-code-input" style={{ flex: '1 1 44px', minWidth: 30, textAlign: 'center', border: 'none', color: !(parseFloat(nr.outQty || '0') > 0) && nr.remarkChecked ? '#9ca3af' : undefined }}
                            placeholder={nr.remarkChecked && !(parseFloat(nr.outQty || '0') > 0) ? '自动' : '编号'}
                            disabled={!nr.remarkChecked || !(parseFloat(nr.outQty || '0') > 0)}
                            title="点这里可选择在库备注编号（含剩余量），也可直接输入"
                            onMouseDown={(e) => {
                              // 点框即开清单（不 preventDefault，仍可正常聚焦/手输）；触屏走 onPointerDown
                              if (remarkPickFor !== nr.key) openRemarkPicker(nr.key, nr.productName, e.currentTarget)
                            }}
                            onPointerDown={(e) => {
                              if (e.pointerType !== 'mouse' && remarkPickFor !== nr.key) openRemarkPicker(nr.key, nr.productName, e.currentTarget)
                            }}
                            value={nr.remarkSuffix} onChange={(e) => { patchNew(nr.key, { remarkSuffix: e.target.value.toUpperCase() }); setRemarkPickFor(null) }} />
                        </div>
                        {renderRemarkPicker(nr.key, (rn) => {
                          const d = rn.indexOf('-')
                          patchNew(nr.key, d > 0
                            ? { remarkPrefix: rn.slice(0, d).toUpperCase(), remarkSuffix: rn.slice(d + 1).toUpperCase() }
                            : { remarkSuffix: rn.toUpperCase() })
                        }, nr.remarkSuffix)}
                      </div>
                    </td>
                    <td><Combobox options={shipperOptions} value={nr.receiver} placeholder="请输入或选择收货人"
                      disabled={parseFloat(nr.inQty) > 0}
                      onChange={(v) => patchNew(nr.key, { receiver: v })} /></td>
                    <td><input className="table-input" placeholder="备注" value={nr.remark} onChange={(e) => patchNew(nr.key, { remark: e.target.value })} /></td>
                    <td className="created-user">-</td>
                    <td>
                      <button className="action-btn save-btn" onClick={() => saveNewRows([nr.key])} title={saving ? '保存中...' : '保存这一行'} disabled={saving}><i className={'fas ' + (saving ? 'fa-spinner fa-spin' : 'fa-save')} /></button>
                      <button className="action-btn delete-btn" onClick={() => removeNew(nr.key)} title="取消"><i className="fas fa-times" /></button>
                    </td>
                  </tr>
                ))}
                {rows.length === 0 && newRows.length === 0 && (
                  <tr><td colSpan={16} style={{ padding: 20, color: '#6b7280' }}>暂无数据</td></tr>
                )}
              </tbody>
            </table>
          </div>
        </div>
      </div>

      {/* 新增记录弹窗（对齐 date-rows-modal：白底黑标题 + 2px 黑边 + Enter 创建） */}
      {rowsModal && (
        <div className="modal-overlay" onClick={closeRowsModal}>
          <div className="modal-content sio-rows-modal-content" onClick={(e) => e.stopPropagation()}
            onKeyDown={(e) => {
              // 对齐旧系统 date-rows-modal：弹窗内按 Enter 直接创建记录（button 上除外，避免双触发）
              if (e.key === 'Enter' && e.target instanceof HTMLElement && e.target.tagName !== 'BUTTON') {
                e.preventDefault()
                createMultipleRows()
              }
            }}>
            <div className="modal-header">
              <h3 className="modal-title">新增记录</h3>
              <button type="button" className="modal-close" onClick={closeRowsModal}>&times;</button>
            </div>
            <div className="modal-body">
              <div className="form-group">
                <label htmlFor="sio-selected-date">选择日期 *</label>
                {/* 自定义日期框（2026-10-27）：固定「年/月/日」显示，不跟系统语言；聚焦直接选中「日」 */}
                <DateField ref={dateInputRef} id="sio-selected-date" className="form-input" value={rowsForm.date}
                  onChange={(iso) => setRowsForm({ ...rowsForm, date: iso })} />
              </div>
              <div className="form-group">
                <label htmlFor="sio-rows-count">要创建的行数 *</label>
                <input type="number" id="sio-rows-count" className="form-input" min={1} max={50} value={rowsForm.count}
                  onChange={(e) => setRowsForm({ ...rowsForm, count: e.target.value })} />
              </div>
              <div className="form-group">
                <label htmlFor="sio-new-record-remark">备注</label>
                <input type="text" id="sio-new-record-remark" className="form-input" placeholder={remarkPlaceholder} value={rowsForm.remark}
                  onChange={(e) => setRowsForm({ ...rowsForm, remark: e.target.value })} />
              </div>
            </div>
            <div className="modal-footer">
              <button className="btn-modal btn-modal-secondary" onClick={closeRowsModal}>取消</button>
              <button className="btn-modal btn-modal-primary" onClick={createMultipleRows}><i className="fas fa-plus" /> 创建记录</button>
            </div>
          </div>
        </div>
      )}

      {/* 导出弹窗（2026-10-27 起日期用 DateField，固定 YYYY/MM/DD + 中文日历）；宽度由 CSS 自适应（小屏不溢出） */}
      {exportOpen && (
        <div className="modal-overlay" onClick={() => setExportOpen(false)}>
          <div className="modal-content" onClick={(e) => e.stopPropagation()}>
            <div className="modal-header">
              <h2><i className="fas fa-file-excel" /> 生成Excel</h2>
              <ModalClose onClick={() => setExportOpen(false)} />
            </div>
            <div className="modal-body">
              <div className="form-group">
                <label>开始日期</label>
                <DateField className="form-input" value={exportForm.start}
                  onChange={(iso) => setExportForm({ ...exportForm, start: iso })} />
                <small style={{ color: '#6b7280', fontSize: 12 }}>可以选择过去或未来的日期</small>
              </div>
              <div className="form-group">
                <label>结束日期</label>
                <DateField className="form-input" value={exportForm.end}
                  onChange={(iso) => setExportForm({ ...exportForm, end: iso })} />
                <small style={{ color: '#6b7280', fontSize: 12 }}>可以选择过去或未来的日期</small>
              </div>
              {system === 'central' && (
                <>
                  <div className="form-group">
                    <label>店面</label>
                    {/* 2026-10-29：原生 select 展开后是系统灰白菜单，换成自绘下拉 */}
                    <SelectField id="export-system" value={exportForm.system}
                      placeholder="请选择系统"
                      options={[{ value: 'j1', label: 'J1' }, { value: 'j2', label: 'J2' }, { value: 'j3', label: 'J3' }]}
                      onChange={(v) => setExportForm({ ...exportForm, system: v })} />
                  </div>
                  <div className="form-group">
                    <label>发票日期</label>
                    <DateField className="form-input" value={exportForm.invoiceDate}
                      onChange={(iso) => setExportForm({ ...exportForm, invoiceDate: iso })} />
                    <small style={{ color: '#6b7280', fontSize: 12 }}>可以选择过去或未来的日期</small>
                  </div>
                  <div className="form-group">
                    <label>发票号码后三位 *</label>
                    <input type="text" className="form-input" maxLength={3} placeholder="输入三位数字（例如：001）" value={exportForm.invoiceSuffix}
                      onChange={(e) => setExportForm({ ...exportForm, invoiceSuffix: e.target.value.replace(/\D/g, '') })} />
                    <small style={{ color: '#6b7280', fontSize: 12 }}>格式示例：J1-2510-001（店面-年月-序号）</small>
                  </div>
                </>
              )}
            </div>
            <div className="modal-footer">
              <button className="btn btn-secondary" onClick={() => setExportOpen(false)}><i className="fas fa-times" /> 取消</button>
              <button className="btn btn-success" onClick={doExport}><i className="fas fa-download" /> 导出Excel</button>
            </div>
          </div>
        </div>
      )}

      {/* 货品进出货统计弹窗（对齐 kunzztest：货品名 100% 精确匹配，统计进货/出货总额） */}
      {checkOpen && (
        <div className="modal-overlay" onClick={() => setCheckOpen(false)}>
          <div className="modal-content product-summary-modal-content" onClick={(e) => e.stopPropagation()}>
            <div className="modal-header">
              <h3 className="modal-title"><i className="fas fa-chart-bar" /> 货品进出货统计</h3>
              <ModalClose onClick={() => setCheckOpen(false)} />
            </div>
            <div className="modal-body">
              <div className="form-group">
                <label>货品名称 *</label>
                <div className="product-summary-search">
                  <input type="text" id="product-summary-name" className="form-input" list="product-summary-name-list" placeholder="输入完整货品名称..." autoComplete="off"
                    value={checkForm.name} onChange={(e) => setCheckForm({ ...checkForm, name: e.target.value })}
                    onKeyDown={(e) => { if (e.key === 'Enter') { e.preventDefault(); doCheck() } }} />
                  <datalist id="product-summary-name-list">
                    {productOptions.map((o) => <option key={o.value + '|' + o.label} value={o.value} />)}
                  </datalist>
                </div>
                <small className="product-summary-hint">须与货品名称完全一致，才会纳入统计</small>
              </div>
              <div className="product-summary-date-row">
                <div className="form-group">
                  <label>开始日期 *</label>
                  <DateField className="form-input" value={checkForm.start}
                    onChange={(iso) => setCheckForm({ ...checkForm, start: iso })} />
                </div>
                <div className="form-group">
                  <label>结束日期 *</label>
                  <DateField className="form-input" value={checkForm.end}
                    onChange={(iso) => setCheckForm({ ...checkForm, end: iso })} />
                </div>
              </div>
              <div className="product-summary-results">
                <div className="product-summary-stat stat-in">
                  <span className="product-summary-stat-label"><i className="fas fa-arrow-down" /> 进货总额 (IN)</span>
                  <span className="product-summary-stat-value">{checkResult ? fmtNum(checkResult.in_total) : '-'}</span>
                </div>
                <div className="product-summary-stat stat-out">
                  <span className="product-summary-stat-label"><i className="fas fa-arrow-up" /> 出货总额 (OUT)</span>
                  <span className="product-summary-stat-value">{checkResult ? fmtNum(checkResult.out_total) : '-'}</span>
                </div>
                <div className="product-summary-stat stat-net">
                  <span className="product-summary-stat-label"><i className="fas fa-balance-scale" /> 净进出货 (IN - OUT)</span>
                  <span className="product-summary-stat-value">
                    {checkResult ? fmtNum(checkResult.total ?? ((checkResult.in_total || 0) - (checkResult.out_total || 0))) : '-'}
                  </span>
                </div>
              </div>
              {checkResult && (checkResult.in_value || checkResult.out_value) && (
                <div className="product-summary-values">
                  <span>进货金额：<b className="val-in">RM {fmtMoney(checkResult.in_value)}</b></span>
                  <span>出货金额：<b className="val-out">RM {fmtMoney(checkResult.out_value)}</b></span>
                  <span>总价（进货 - 出货）：<b className={'val-total' + (((parseFloat(String(checkResult.in_value)) || 0) - (parseFloat(String(checkResult.out_value)) || 0)) < 0 ? ' neg' : '')}>RM {fmtMoney((parseFloat(String(checkResult.in_value)) || 0) - (parseFloat(String(checkResult.out_value)) || 0))}</b></span>
                </div>
              )}
              {checkResult && checkResult.records && checkResult.records.length > 0 && (
                <div className="product-summary-detail">
                  <div className="product-summary-detail-title">进出明细（共 {checkResult.record_count} 条）</div>
                  <div className="product-summary-detail-scroll">
                    <table className="product-summary-detail-table">
                      <thead>
                        <tr><th>日期</th><th>类型</th><th className="num">进货</th><th className="num">出货</th><th className="num">单价</th><th>收货单位/出货人</th><th>备注</th></tr>
                      </thead>
                      <tbody>
                        {checkResult.records.map((r, i) => (
                          <tr key={i}>
                            <td className="date-cell nowrap">
                              <div className="detail-date">{r.date}</div>
                              {r.time && <div className="detail-time">{r.time}</div>}
                            </td>
                            <td className="type-cell">{r.type || ''}</td>
                            <td className="num cell-in">{Number(r.in_quantity) > 0 ? fmtNum(r.in_quantity) : ''}</td>
                            <td className="num cell-out">{Number(r.out_quantity) > 0 ? fmtNum(r.out_quantity) : ''}</td>
                            <td className="num">{fmtMoney(r.price)}</td>
                            <td className="receiver-cell">{r.receiver || ''}</td>
                            <td className="remark">{r.remark || ''}</td>
                          </tr>
                        ))}
                      </tbody>
                    </table>
                  </div>
                </div>
              )}
              <div className="product-summary-meta" id="product-summary-meta">
                {checkLoading ? '查询中...' : checkResult
                  ? (checkResult.record_count === 0
                    ? `未找到货品「${checkForm.name.trim()}」在 ${checkForm.start} 至 ${checkForm.end} 的记录`
                    : `货品「${checkForm.name.trim()}」共 ${checkResult.record_count} 条记录（名称 100% 匹配）`)
                  : ''}
              </div>
            </div>
            <div className="modal-footer">
              <button className="btn btn-secondary" onClick={() => setCheckOpen(false)}><i className="fas fa-times" /> 取消</button>
              <button className="btn btn-primary" onClick={doCheck} disabled={checkLoading}>
                <i className={'fas ' + (checkLoading ? 'fa-spinner fa-spin' : 'fa-search')} /> 查询
              </button>
            </div>
          </div>
        </div>
      )}

      {/* 日历弹窗（对齐 calendar-popup） */}
      {calOpen && (
        <div className="calendar-popup" style={calPos || { top: 120, left: 24 }}>
          <div className="calendar-header">
            <button className="calendar-nav-btn" onClick={() => { if (calMonth === 0) { setCalMonth(11); setCalYear(calYear - 1) } else setCalMonth(calMonth - 1) }}><i className="fas fa-chevron-left" /></button>
            <div className="calendar-month-year">
              <select value={calMonth} onChange={(e) => setCalMonth(Number(e.target.value))}>
                {MONTHS.map((m, i) => <option key={m} value={i}>{m}</option>)}
              </select>
              <select value={calYear} onChange={(e) => setCalYear(Number(e.target.value))}>
                {/* 年份范围（2026-10-27 修改）：原来只生成到「今年」，选不到 2027 及以后；
                    现在给到 今年+5 年，方便查/选未来日期（预登下次账、排期类数据）。 */}
                {(() => {
                  const yTo = new Date().getFullYear() + 5
                  const yFrom = Math.min(2020, calYear)
                  return Array.from({ length: yTo - yFrom + 1 }, (_, i) => yFrom + i)
                    .map(y => <option key={y} value={y}>{y}年</option>)
                })()}
              </select>
            </div>
            <button className="calendar-nav-btn" onClick={() => { if (calMonth === 11) { setCalMonth(0); setCalYear(calYear + 1) } else setCalMonth(calMonth + 1) }}><i className="fas fa-chevron-right" /></button>
          </div>
          <div className="calendar-weekdays">
            {['日', '一', '二', '三', '四', '五', '六'].map(w => <div key={w} className="calendar-weekday">{w}</div>)}
          </div>
          <div className="calendar-days">
            {calDays.map((c, i) => {
              const date = new Date(c.y, c.m, c.d)
              const t = date.getTime()
              const isStart = calStart && t === calStart.getTime() && !c.other
              const isEnd = calEnd && t === calEnd.getTime() && !c.other
              const isRange = !c.other && ((calStart && calEnd && t > calStart.getTime() && t < calEnd.getTime()) || inRange(c.y, c.m, c.d))
              const isToday = !c.other && t === new Date().setHours(0, 0, 0, 0)
              return (
                <div key={i}
                  className={'calendar-day' + (c.other ? ' other-month' : '') + (isToday ? ' today' : '') + (isStart ? ' start-date' : '') + (isEnd ? ' end-date' : '') + (isRange ? ' in-range' : '')}
                  onClick={() => pickDay(c.y, c.m, c.d)}
                  onMouseEnter={() => { if (calStart && !calEnd) setCalPreview(date) }}>
                  {c.d}
                </div>
              )
            })}
          </div>
        </div>
      )}

      {/* 回到顶部 */}
      {showTop && (
        <button className="back-to-top" onClick={() => window.scrollTo({ top: 0, behavior: 'smooth' })} title="回到顶部">
          <i className="fas fa-chevron-up" />
        </button>
      )}

      {undo && (
        <div className="sio-undo-bar">
          <span>已删除 {undo.count} 条记录</span>
          <button type="button" onClick={undoDelete}>撤销 <span className="sio-undo-shortcut">(Ctrl+Shift+Z)</span></button>
        </div>
      )}

      {/* 本地 AI 助手聊天球（查询问答 + 进出货草稿确认） */}
      <AiAssistant system={system} onSaved={() => { load(page) }} />

      {/* 删除前输入共用 PIN（task 2026-12-11-delete-pin） */}
      {pinAsk && (
        <DeletePinDialog
          title={pinAsk.title}
          onCancel={() => setPinAsk(null)}
          onVerified={(token) => { const job = pinAsk; setPinAsk(null); job.run(token) }}
          onRevoked={() => { setPinAsk(null); setCanDelete(false); setBatchMode(false); setSelected(new Set()) }}
        />
      )}

      {/* 有未保存的新增行/编辑中行时，离开本页先确认 */}
      <SaveGuardDialog
        days={askOpen ? unsavedCount() : 0}
        blocked={blocker.state === 'blocked'}
        onKeep={askKeep}
        onSaveGo={askSaveThenGo}
      />

    </div>
  )
}
