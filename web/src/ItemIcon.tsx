import { useState } from 'react'
import { displayName } from './names'

export default function ItemIcon({ id, count, countPrefix = '', label, decorative = false, size = 'item' }: {
  id?: string; count?: number; countPrefix?: string; label?: string; decorative?: boolean
  size?: 'item' | 'strip' | 'grid'
}) {
  const [failedSrc, setFailedSrc] = useState('')
  const [namespace, path] = id?.split(':', 2) ?? []
  const src = path && /^#?[a-z0-9_.-]+$/.test(namespace) && /^[a-z0-9_./-]+$/.test(path)
    ? `/api/icon/${encodeURIComponent(namespace)}/${path}` : ''
  const name = label ?? (id ? displayName(id) : 'Empty slot')
  const [first = '??', second] = (id ? displayName(id) : label)?.match(/[a-z0-9]+/gi) ?? []
  const initials = (second ? first.charAt(0) + second.charAt(0) : first.slice(0, 2)).toUpperCase()
  return <span className="item-slot" data-size={size} title={name} role={decorative ? undefined : "img"} aria-hidden={decorative || undefined}
    aria-label={decorative ? undefined : count === undefined ? name : `${count} × ${name}`}>
    {src && failedSrc !== src
      ? <img src={src} alt="" loading="lazy" decoding="async" onError={() => setFailedSrc(src)} />
      : (id || label) && <span className="item-placeholder" aria-hidden="true">{initials}</span>}
    {count !== undefined && <span className="slot-count" aria-hidden="true">{countPrefix}{count}</span>}
  </span>
}
