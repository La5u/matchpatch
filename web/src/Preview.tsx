import { useEffect, useRef, useState } from 'react'
import type { ReactNode } from 'react'
import { strToU8, zipSync } from 'fflate'
import type { ExportFormat } from './types'

export interface PreviewState {
  format: ExportFormat
  files?: Record<string, string>
  error?: string
  warnings?: string[]
}

interface FileNode {
  name: string
  path: string
  children: Map<string, FileNode>
}

function fileTree(paths: string[]) {
  const root = new Map<string, FileNode>()
  for (const path of paths) {
    let children = root
    let partial = ''
    for (const part of path.split('/')) {
      partial = partial ? `${partial}/${part}` : part
      let node = children.get(part)
      if (!node) {
        node = { name: part, path: partial, children: new Map() }
        children.set(part, node)
      }
      children = node.children
    }
  }
  return root
}

function FileTree({ nodes, selected, select }: {
  nodes: Map<string, FileNode>
  selected: string
  select: (path: string) => void
}) {
  return <ul className="file-tree">
    {[...nodes.values()].map(node => <li key={node.path}>
      {node.children.size ? <details open>
        <summary>{node.name}</summary>
        <FileTree nodes={node.children} selected={selected} select={select} />
      </details> : <button type="button" className="file-button" aria-current={node.path === selected ? 'true' : undefined}
        onClick={() => select(node.path)}>{node.name}</button>}
    </li>)}
  </ul>
}

function download(filename: string, blob: Blob) {
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.download = filename
  link.href = url
  link.click()
  window.setTimeout(() => URL.revokeObjectURL(url), 1000)
}

function Code({ content }: { content: string }) {
  // Tokenize for display only. React renders the original text as escaped content.
  const tokens = content.split(/("(?:[^"\\]|\\.)*"|\b(?:true|false|null|const|let|function|return)\b|\b\d+(?:\.\d+)?\b)/g)
  return <pre tabIndex={0}><code>{tokens.map((token, index) => {
    if (index % 2 === 0) return token
    const type = token.startsWith('"')
      ? (tokens[index + 1]?.trimStart().startsWith(':') ? 'key' : 'string')
      : 'literal'
    return <span className={`syntax-${type}`} key={index}>{token}</span>
  })}</code></pre>
}

export default function Preview({ preview, packName, collisionStatus, onClose }: {
  preview: PreviewState
  packName: string
  collisionStatus: ReactNode
  onClose: () => void
}) {
  const dialog = useRef<HTMLDialogElement>(null)
  const [path, setPath] = useState('')
  const [feedback, setFeedback] = useState('')
  const files = preview.files
  const paths = Object.keys(files ?? {}).sort((a, b) => {
    if (a === 'pack.mcmeta') return -1
    if (b === 'pack.mcmeta') return 1
    return a.localeCompare(b)
  })
  const currentPath = files && Object.hasOwn(files, path) ? path : paths[0]
  const content = files?.[currentPath] ?? ''

  useEffect(() => {
    const element = dialog.current!
    element.showModal()
    return () => element.close()
  }, [])

  async function copyFile() {
    try {
      await navigator.clipboard.writeText(content)
      setFeedback('Copied to clipboard.')
    } catch {
      const field = document.createElement('textarea')
      field.value = content
      field.className = 'clipboard-field'
      const focused = document.activeElement as HTMLElement | null
      dialog.current?.append(field)
      field.select()
      try {
        setFeedback(document.execCommand('copy') ? 'Copied to clipboard.' : 'Select the code to copy it manually.')
      } catch {
        setFeedback('Select the code to copy it manually.')
      } finally {
        field.remove()
        focused?.focus()
      }
    }
  }

  function downloadAll() {
    if (!files || !paths.length) return
    if (preview.format === 'kubejs' && paths.length === 1 && currentPath.endsWith('.js')) {
      download(currentPath.split('/').at(-1)!, new Blob([content], { type: 'text/javascript' }))
      return
    }
    const archive = zipSync(Object.fromEntries(paths.map(key => [key, strToU8(files[key])])), { level: 1 })
    download(`${packName}.zip`, new Blob([new Uint8Array(archive)], { type: 'application/zip' }))
  }

  return <dialog ref={dialog} className="preview-dialog" aria-labelledby="preview-title"
    onCancel={event => { event.preventDefault(); onClose() }}>
    <header className="dialog-heading">
      <div><h2 id="preview-title">Generated output</h2>
        <p>{preview.format === 'datapack' ? 'Datapack (JSON)' : 'KubeJS (.js)'}
          {files && ` · ${paths.length} ${paths.length === 1 ? 'file' : 'files'}`}</p>
      </div>
      <button type="button" className="button icon-button" aria-label="Close preview" onClick={onClose}>×</button>
    </header>
    {collisionStatus}
    {preview.warnings?.map(warning => <p key={warning} className="export-status export-warning">{warning}</p>)}
    {preview.error ? <p className="dialog-message error-text" role="alert">{preview.error}</p> : files ?
      (paths.length ? <div className="preview-body">
        <nav className="file-sidebar" aria-label="Generated files"><FileTree nodes={fileTree(paths)} selected={currentPath}
          select={next => { setPath(next); setFeedback('') }} /></nav>
        <div className="code-pane"><div className="code-path"><code>{currentPath}</code></div><Code content={content} /></div>
      </div> : <p className="dialog-message">This plan generated no files.</p>) :
      <p className="dialog-message" role="status">Generating preview…</p>}
    {paths.length > 0 && <footer className="dialog-footer">
      <span role="status">{feedback}</span>
      <button type="button" className="button" onClick={copyFile}>Copy file</button>
      <button type="button" className="button primary" onClick={downloadAll}>
        {preview.format === 'datapack' ? 'Download datapack ZIP' : paths.length === 1 && currentPath.endsWith('.js') ? 'Download script' : 'Download KubeJS ZIP'}
      </button>
    </footer>}
  </dialog>
}
