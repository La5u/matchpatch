import { createContext, useContext, useState } from 'react'
import { itemSprite } from './itemSprites'
import { displayName } from './names'

export const LiveIcons = createContext(false)

export default function ItemIcon({ id, count, countPrefix = '', label, decorative = false }: {
  id?: string; count?: number; countPrefix?: string; label?: string; decorative?: boolean
}) {
  const live = useContext(LiveIcons)
  const [failedSrc, setFailedSrc] = useState('')
  const [namespace, path] = id?.split(':', 2) ?? []
  const src = live && path && /^[a-z0-9_.-]+$/.test(namespace) && /^[a-z0-9_./-]+$/.test(path)
    ? `/api/icon/${namespace}/${path}` : ''
  const name = label ?? (id ? displayName(id) : 'Empty slot')
  const sprite = id || label ? itemSprite(id ?? name) : []
  return <span className="item-slot" title={name} role={decorative ? undefined : "img"} aria-hidden={decorative || undefined}
    aria-label={decorative ? undefined : count === undefined ? name : `${count} × ${name}`}>
    {src && failedSrc !== src
      ? <img src={src} alt="" loading="lazy" decoding="async" onError={() => setFailedSrc(src)} />
      : sprite.length > 0 && <svg viewBox="0 0 16 16" shapeRendering="crispEdges" aria-hidden="true">
        {sprite.map(([fill, d], index) => <path key={index} fill={fill} d={d} />)}
      </svg>}
    {count !== undefined && <span className="slot-count" aria-hidden="true">{countPrefix}{count}</span>}
  </span>
}
