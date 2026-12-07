import { useEffect, useState } from 'react'
import type { Dispatch, SetStateAction } from 'react'
import { applyRemote, connect, previewRemote } from './api'
import { DEMO_REPORT } from './demo'
import { generateOfflinePreview } from './offline'
import Conversions from './Conversions'
import Preview from './Preview'
import type { PreviewState } from './Preview'
import { BrokenTagTable, CollisionTable, CoverageTable, DuplicateTable, isPositiveInteger, isResourceId, RecipeTable, UntaggedTable } from './Triage'
import type { AuditReport, ExportFormat, HealthResponse, PatchPlan } from './types'

const PACK_NAME = 'matchpatch_generated'

const panels = [
  { id: 'untagged', icon: '◇', title: 'Untagged Lookalikes', description: 'Approve shared item tags for modded items that fit the same category.' },
  { id: 'recipes', icon: '⇄', title: 'Hardcoded Recipes', description: 'Replace fixed vanilla ingredients with shared tags and adjust recipe yields.' },
  { id: 'collisions', icon: '×', title: 'Recipe Collisions', description: 'Choose which recipes to disable when the same input produces different items.' },
  { id: 'brokenTags', icon: '#', title: 'Broken / Split Tags', description: 'Review empty ingredient tags and bridge equivalent tags across namespaces.' },
  { id: 'duplicates', icon: '▤', title: 'Cross-Mod Duplicates', description: 'Group equivalent items from different mods under a shared item tag.' },
  { id: 'wood', icon: '▦', title: 'Wood & Decor Matrix', description: 'See which decor mods provide variants for each wood set.' },
  { id: 'conversions', icon: '+', title: 'Custom Conversions', description: 'Turn one input item into a set number of output items with a shapeless recipe.' },
] as const

type Tab = typeof panels[number]['id']
type Connection =
  | { mode: 'loading' }
  | { mode: 'demo'; report: AuditReport }
  | { mode: 'live'; report: AuditReport | null; health: HealthResponse; error: string | null }

function useSelection() {
  const [selected, setSelection] = useState<Set<string>>(new Set())
  function setSelected(ids: string[], checked: boolean) {
    setSelection(previous => {
      const next = new Set(previous)
      for (const id of ids) {
        if (checked) next.add(id)
        else next.delete(id)
      }
      return next
    })
  }
  return { selected, setSelected }
}

function updateField(setter: Dispatch<SetStateAction<Record<string, string>>>, key: string, value: string) {
  setter(previous => ({ ...previous, [key]: value }))
}

function Metrics({ report }: { report: AuditReport }) {
  const { summary } = report
  const metrics = [
    { label: 'Mods scanned', value: summary.modsScanned, className: 'mod-stat', symbol: '▧' },
    { label: 'Items scanned', value: summary.itemsScanned, className: 'item-stat', symbol: '◇' },
    { label: 'Recipes scanned', value: summary.recipesScanned, className: 'recipe-stat', symbol: '≡' },
  ]
  return <section className="metrics" aria-label="Audit summary">
    {metrics.map(metric => <div className="metric" key={metric.label}>
      <span className={`metric-icon ${metric.className}`} aria-hidden="true">{metric.symbol}</span>
      <div><span className="metric-label">{metric.label}</span><strong>{metric.value.toLocaleString()}</strong></div>
    </div>)}
    <div className="metric health-metric">
      <span className="metric-icon health-stat" aria-hidden="true">⌁</span>
      <div><span className="metric-label">Health score</span><strong>{summary.healthScore}<small> / 100</small></strong></div>
      <meter aria-label="Health score" max={100} value={summary.healthScore} />
    </div>
  </section>
}

function AuditWorkspace({ report, health }: { report: AuditReport; health?: HealthResponse }) {
  const [tab, setTab] = useState<Tab>('untagged')
  const untagged = useSelection()
  const recipes = useSelection()
  const duplicates = useSelection()
  const removals = useSelection()
  const bridges = useSelection()
  const [overrides, setOverrides] = useState<Record<string, string>>({})
  const [editedTags, setEditedTags] = useState<Record<string, string>>({})
  const [conversions, setConversions] = useState<PatchPlan['customConversions']>([])
  const [format, setFormat] = useState<ExportFormat>('datapack')
  const [preview, setPreview] = useState<PreviewState | null>(null)
  const [applying, setApplying] = useState(false)
  const [applyStatus, setApplyStatus] = useState<{ text: string; error: boolean } | null>(null)

  const tagItems = new Map<string, Set<string>>()
  function addTagItems(tag: string, ids: string[]) {
    const items = tagItems.get(tag) ?? new Set<string>()
    for (const id of ids) items.add(id)
    tagItems.set(tag, items)
  }

  let invalidTag = false
  let invalidOverride = false
  for (const finding of report.untaggedLookalikes) {
    if (untagged.selected.has(finding.id)) addTagItems(finding.suggestedTag, [finding.itemId])
  }
  for (const group of report.duplicateGroups) {
    if (!duplicates.selected.has(group.id)) continue
    const tag = (editedTags[group.id] ?? group.suggestedTag).trim()
    if (!isResourceId(tag)) invalidTag = true
    addTagItems(tag, group.items.map(item => item.id))
  }

  for (const finding of report.brokenTags ?? []) {
    if (finding.suggestedBridgeTag && bridges.selected.has(finding.id)) {
      addTagItems(finding.tag, [finding.suggestedBridgeTag])
    }
  }

  const recipeRewrites = report.hardcodedRecipes.filter(finding =>
    recipes.selected.has(finding.id) && !removals.selected.has(finding.recipeId),
  ).map(finding => {
    const override = overrides[finding.recipeId] ?? ''
    if (override && !isPositiveInteger(override)) invalidOverride = true
    return {
      recipeId: finding.recipeId,
      fromItem: finding.hardcodedItem,
      toTag: finding.suggestedTag,
      outputCountOverride: override ? Number(override) : null,
    }
  })
  const plan: PatchPlan = {
    mcVersion: report.mcVersion,
    loader: report.loader,
    packName: PACK_NAME,
    tagAdditions: [...tagItems].map(([tag, items]) => ({ tag, items: [...items] })),
    recipeRewrites,
    recipeRemovals: [...removals.selected],
    customConversions: conversions,
  }

  const additions = plan.tagAdditions.reduce((count, addition) => count + addition.items.length, 0)
  const total = additions + recipeRewrites.length + plan.recipeRemovals.length + conversions.length
  const invalid = invalidTag ? 'Use a namespaced tag such as forge:flour for every selected duplicate group.'
    : invalidOverride ? 'Use a positive whole number for each selected recipe’s output count.' : ''
  const applyBlocked = !health ? 'Apply is available when connected to Minecraft.'
    : !health.canApply ? 'This Minecraft server has disabled applying patches.'
    : invalid || (!total ? 'Select at least one fix to apply.' : '')
  const liveKubeOverrides = health && format === 'kubejs' &&
    recipeRewrites.some(rewrite => rewrite.outputCountOverride !== null)
  const counts = {
    untagged: report.summary.untaggedCount,
    recipes: report.summary.hardcodedRecipeCount,
    duplicates: report.summary.duplicateGroupCount,
    collisions: report.summary.collisionCount ?? 0,
    brokenTags: report.summary.brokenTagCount ?? 0,
    wood: report.summary.woodGapCount,
    conversions: conversions.length,
  }
  const info = panels.find(panel => panel.id === tab)!

  async function openPreview() {
    const pending = { format }
    setPreview(pending)
    try {
      const files = health ? await previewRemote(format, plan) : generateOfflinePreview(format, plan)
      setPreview(current => current === pending ? { format, files } : current)
    } catch (error) {
      const message = error instanceof Error ? error.message : 'Preview failed.'
      setPreview(current => current === pending ? { format, error: message } : current)
    }
  }

  async function apply() {
    setApplying(true)
    setApplyStatus(null)
    try {
      const result = await applyRemote(format, plan)
      if (!result.ok) throw new Error('Minecraft could not apply the patch.')
      const count = result.writtenFiles.length
      setApplyStatus({
        text: `Wrote ${count} ${count === 1 ? 'file' : 'files'}. ${result.reloaded ? 'Minecraft reloaded.' : 'Minecraft still needs a reload.'}`,
        error: !result.reloaded,
      })
    } catch (error) {
      setApplyStatus({ text: error instanceof Error ? error.message : 'Apply failed.', error: true })
    } finally {
      setApplying(false)
    }
  }

  return <div className="workspace">
    <aside className="sidebar">
      <div className="rail-heading">Triage</div>
      <nav className="tab-list" role="tablist" aria-label="Audit sections" aria-orientation="vertical">
        {panels.map((panel, index) => <button key={panel.id} id={`tab-${panel.id}`} type="button" role="tab"
          aria-selected={tab === panel.id} aria-controls="audit-panel" tabIndex={tab === panel.id ? 0 : -1}
          onClick={() => setTab(panel.id)}
          onKeyDown={event => {
            const last = panels.length - 1
            const target = { ArrowDown: (index + 1) % panels.length, ArrowUp: (index + last) % panels.length,
              ArrowRight: (index + 1) % panels.length, ArrowLeft: (index + last) % panels.length,
              Home: 0, End: last }[event.key]
            if (target === undefined) return
            event.preventDefault()
            setTab(panels[target].id)
            document.getElementById(`tab-${panels[target].id}`)?.focus()
          }}>
          <span className="tab-icon" aria-hidden="true">{panel.icon}</span>
          <span>{panel.title}</span><span className="tab-count" title={panel.id === 'wood' ? 'Coverage gaps' : undefined}>{counts[panel.id]}</span>
        </button>)}
      </nav>
      <div className="rail-meta">
        <span>Minecraft {report.mcVersion} · {report.loader}</span>
        <span>Item tag namespace <code>{report.tagNamespace}</code></span>
      </div>
    </aside>
    <div className="work-area">
      <main className="main-content">
        <div className="overview">
          <h1>Modpack audit</h1>
          <p>Review compatibility findings and build a patch for your modpack.</p>
        </div>
        {!health && <div className="demo-banner">
          <span className="info-icon" aria-hidden="true">i</span>
          <strong>Demo Mode (Standalone)</strong>
          <span>Explore a sample modpack and export fixes locally.</span>
        </div>}
        <Metrics report={report} />
        <section className="triage-panel" role="tabpanel" id="audit-panel" aria-labelledby={`tab-${tab}`}>
          <div className="section-heading">
            <h2>{info.title}</h2><p>{info.description}</p>
          </div>
          {tab === 'untagged' && <UntaggedTable findings={report.untaggedLookalikes} {...untagged} />}
          {tab === 'recipes' && <RecipeTable findings={report.hardcodedRecipes} {...recipes} overrides={overrides}
            setOverride={(id, value) => updateField(setOverrides, id, value)} />}
          {tab === 'collisions' && <CollisionTable findings={report.recipeCollisions ?? []} {...removals} />}
          {tab === 'brokenTags' && <BrokenTagTable findings={report.brokenTags ?? []} {...bridges} />}
          {tab === 'duplicates' && <DuplicateTable groups={report.duplicateGroups} {...duplicates} editedTags={editedTags}
            setTag={(id, value) => updateField(setEditedTags, id, value)} />}
          {tab === 'wood' && <CoverageTable matrix={report.woodMatrix} />}
          {tab === 'conversions' && <Conversions conversions={conversions} onChange={setConversions} demo={!health} />}
        </section>
      </main>
      <footer className="export-panel" aria-label="Export and apply">
        {!invalid && liveKubeOverrides && <p className="export-status export-warning">
          The Minecraft KubeJS exporter skips output count overrides. Live Datapack exports include them.
        </p>}
        {(invalid || applyStatus) && <div className={`export-status ${invalid || applyStatus?.error ? 'error-text' : ''}`}
          role={invalid || applyStatus?.error ? 'alert' : 'status'}>{invalid || applyStatus?.text}</div>}
        <div className="export-row">
          <div className="selection-summary" aria-live="polite">
            <div><span className="selection-count">{total}</span> <strong>{total === 1 ? 'fix' : 'fixes'} selected</strong></div>
            <span>{additions} tag additions · {recipeRewrites.length} recipe rewrites · {plan.recipeRemovals.length} recipe removals · {conversions.length} conversions</span>
          </div>
          <fieldset className="format-switch">
            <legend className="sr-only">Export format</legend>
            <label><input type="radio" name="format" checked={format === 'datapack'} onChange={() => setFormat('datapack')} /><span>Datapack (JSON)</span></label>
            <label><input type="radio" name="format" checked={format === 'kubejs'} onChange={() => setFormat('kubejs')} /><span>KubeJS (.js)</span></label>
          </fieldset>
          <button className="button preview-button" type="button" onClick={openPreview} disabled={Boolean(invalid)}>
            Preview Generated Output
          </button>
          <span className="apply-control" title={applyBlocked || undefined} tabIndex={applyBlocked ? 0 : undefined}
            aria-label={applyBlocked || undefined}>
            <button className="button primary" type="button" onClick={apply} disabled={Boolean(applyBlocked) || applying}>
              {applying ? 'Applying…' : 'Apply & /reload in Minecraft'}
            </button>
          </span>
        </div>
      </footer>
    </div>
    {preview && <Preview preview={preview} packName={PACK_NAME} onClose={() => setPreview(null)} />}
  </div>
}

export default function App() {
  const [connection, setConnection] = useState<Connection>({ mode: 'loading' })
  const [attempt, setAttempt] = useState(0)

  useEffect(() => {
    const controller = new AbortController()
    connect(AbortSignal.any([controller.signal, AbortSignal.timeout(6000)])).then(result => {
      if (controller.signal.aborted) return
      setConnection(result ? { mode: 'live', ...result } : { mode: 'demo', report: DEMO_REPORT })
    })
    return () => controller.abort()
  }, [attempt])

  return <>
    <header className="app-header">
      <div className="brand"><span className="brand-mark" aria-hidden="true"><i /><i /><i /></span><span>Match &amp; <span>Patch</span></span></div>
      {connection.mode === 'live' && <span className="connection-badge live">
        <i aria-hidden="true" /> Connected to Minecraft ({connection.health.mcVersion} {connection.health.loader})
      </span>}
      {connection.mode === 'demo' && <span className="connection-badge demo"><i aria-hidden="true" /> Standalone</span>}
    </header>
    {connection.mode === 'loading' ? <main className="connection-message"><p role="status">Loading modpack audit…</p></main>
      : connection.report ? <AuditWorkspace report={connection.report} health={connection.mode === 'live' ? connection.health : undefined} />
      : <main className="connection-message">
        <h1>Modpack audit unavailable</h1><p role="alert">{connection.mode === 'live' && connection.error}</p>
        <button className="button" type="button" onClick={() => {
          setConnection({ mode: 'loading' })
          setAttempt(previous => previous + 1)
        }}>Retry connection</button>
      </main>}
  </>
}
