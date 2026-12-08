import { useEffect, useMemo, useState } from 'react'
import type { Dispatch, SetStateAction } from 'react'
import { applyRemote, changeAppliedState, checkPlan, connect, fetchSnapshot, fetchState, previewRemote } from './api'
import { DEMO_REPORT, demoSnapshot } from './demo'
import { generateOfflinePreview } from './offline'
import Conversions from './Conversions'
import { LiveIcons } from './ItemIcon'
import { RecipeAssets } from './RecipeGrid'
import ManualFix from './ManualFix'
import Preview, { downloadGeneratedFiles } from './Preview'
import type { PreviewState } from './Preview'
import { BrokenTagTable, CollisionTable, CoverageTable, DuplicateTable, displayName, isPositiveInteger, isResourceId, RecipeTable, UntaggedTable } from './Triage'
import type { ApplyState, AuditReport, ExportFormat, HealthResponse, ManualPatch, PatchPlan, RecipeCollisionFinding, RegistrySnapshot } from './types'

const PACK_NAME = 'matchpatch_generated'

const panels = [
  { id: 'untagged', icon: '◇', title: 'Items', description: 'Modded items that should work in shared recipes' },
  { id: 'recipes', icon: '⇄', title: 'Picky Recipes', description: 'Let recipes use equivalent ingredients from other mods.' },
  { id: 'collisions', icon: '×', title: 'Conflicts', description: 'Choose which recipe to keep when the same ingredients make different items.' },
  { id: 'brokenTags', icon: '#', title: 'Broken Groups', description: 'Help recipes find ingredients from matching groups.' },
  { id: 'duplicates', icon: '▤', title: 'Duplicates', description: 'Let recipes use equivalent items from different mods.' },
  { id: 'wood', icon: '▦', title: 'Wood Furniture Report', description: 'See which wood types each furniture mod supports.' },
  { id: 'conversions', icon: '+', title: 'Custom Conversions', description: 'Create a crafting recipe that turns one item into another.' },
  { id: 'manual', icon: '✎', title: 'Manual Fix', description: 'Change ingredient groups or disable individual recipes.' },
] as const

const panelGroups = [
  { title: 'Fixes', panels: panels.slice(0, 5) },
  { title: 'Reports & Advanced', panels: panels.slice(5) },
]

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
  return { selected, setSelected, setSelection }
}

function updateField(setter: Dispatch<SetStateAction<Record<string, string>>>, key: string, value: string) {
  setter(previous => ({ ...previous, [key]: value }))
}

function Metrics({ report }: { report: AuditReport }) {
  const { summary } = report
  const gaps = summary.untaggedCount + summary.hardcodedRecipeCount + summary.duplicateGroupCount
    + summary.woodGapCount + (summary.collisionCount ?? 0) + (summary.brokenTagCount ?? 0)
  return <p className="header-metrics" aria-label="Audit summary">
    {summary.modsScanned.toLocaleString()} mods · {gaps.toLocaleString()} gaps · Health <strong>{summary.healthScore}/100</strong>
  </p>
}

function CollisionWarning({ findings, onDisable, showTechnical }: {
  showTechnical: boolean
  findings: RecipeCollisionFinding[]
  onDisable: (recipeId: string) => void
}) {
  if (!findings.length) return null
  return <section className="collision-warning" aria-label="New recipe collisions">
    <strong role="status">These fixes would create {findings.length} new {findings.length === 1 ? 'recipe conflict' : 'recipe conflicts'}.</strong>
    <ul>
      {findings.map(({ id, recipeA, recipeB }) => <li key={id}>
        <span>{showTechnical ? <><code>{recipeA}</code> and <code>{recipeB}</code></>
          : `${displayName(recipeA)} and ${displayName(recipeB)}`}</span>
        <button className="button" type="button" onClick={() => onDisable(recipeB)}>
          Disable {showTechnical ? recipeB : displayName(recipeB)}
        </button>
      </li>)}
    </ul>
  </section>
}

function AuditWorkspace({ report, health, showTechnical }: {
  report: AuditReport
  health?: HealthResponse
  showTechnical: boolean
}) {
  const [tab, setTab] = useState<Tab>('untagged')
  const untagged = useSelection()
  const recipes = useSelection()
  const duplicates = useSelection()
  const removals = useSelection()
  const bridges = useSelection()
  const [overrides, setOverrides] = useState<Record<string, string>>({})
  const [editedTags, setEditedTags] = useState<Record<string, string>>({})
  const [conversions, setConversions] = useState<PatchPlan['customConversions']>([])
  const [manualPatch, setManualPatch] = useState<ManualPatch>({ tagAdditions: [], recipeRewrites: [], recipeRemovals: [] })
  const [liveSnapshot, setLiveSnapshot] = useState<RegistrySnapshot | null>(null)
  const [snapshotError, setSnapshotError] = useState('')
  const [snapshotAttempt, setSnapshotAttempt] = useState(0)
  const [format, setFormat] = useState<ExportFormat>('datapack')
  const [target, setTarget] = useState('')
  const [applied, setApplied] = useState<ApplyState | null>(null)
  const [stateError, setStateError] = useState('')
  const [stateAttempt, setStateAttempt] = useState(0)
  const [preview, setPreview] = useState<PreviewState | null>(null)
  const [planCheck, setPlanCheck] = useState<{ key: string; findings: RecipeCollisionFinding[]; error?: string }>()
  const [applying, setApplying] = useState(false)
  const [applyStatus, setApplyStatus] = useState<{ text: string; error: boolean; issues?: string[] } | null>(null)

  function hydrate(state: ApplyState) {
    const saved = state.plan
    const savedTags = new Map((saved?.tagAdditions ?? []).map(({ tag, items }) =>
      [tag.replace(/^#/, ''), new Set(items)],
    ))
    // Consume matching audit selections first. Fixes that no longer appear in the live audit
    // remain editable in Manual Fix, including disabled recipes and rewrites already on disk.
    function take(tag: string, ids: string[]) {
      const members = savedTags.get(tag.replace(/^#/, ''))
      if (!members || !ids.every(id => members.has(id))) return false
      ids.forEach(id => members.delete(id))
      return true
    }
    const groupIds = report.duplicateGroups.filter(group => take(group.suggestedTag, group.items.map(item => item.id)))
      .map(group => group.id)
    duplicates.setSelection(new Set(groupIds))
    untagged.setSelection(new Set(report.untaggedLookalikes.filter(finding => take(finding.suggestedTag, [finding.itemId]))
      .map(finding => finding.id)))
    bridges.setSelection(new Set((report.brokenTags ?? []).filter(finding =>
      finding.suggestedBridgeTag && take(finding.tag, [finding.suggestedBridgeTag]),
    ).map(finding => finding.id)))
    const existing = new Map((saved?.recipeRewrites ?? []).map(rewrite => [`${rewrite.recipeId} ${rewrite.fromItem}`, rewrite]))
    const counts: Record<string, string> = {}
    const selected = report.hardcodedRecipes.filter(finding => {
      const key = `${finding.recipeId} ${finding.hardcodedItem}`
      const rewrite = existing.get(key)
      if (!rewrite || finding.rewritable === false || rewrite.toTag !== finding.suggestedTag) return false
      if (finding.duplicateGroupId && report.duplicateGroups.some(group => group.id === finding.duplicateGroupId)
        && !groupIds.includes(finding.duplicateGroupId)) return false
      existing.delete(key)
      if (rewrite.outputCountOverride !== null) counts[rewrite.recipeId] = String(rewrite.outputCountOverride)
      return true
    })
    recipes.setSelection(new Set(selected.map(finding => finding.id)))
    setOverrides(counts)
    setEditedTags({})
    const removed = new Set(saved?.recipeRemovals ?? [])
    const collisionRecipes = new Set((report.recipeCollisions ?? []).flatMap(finding => [finding.recipeA, finding.recipeB]))
    removals.setSelection(new Set([...removed].filter(id => collisionRecipes.has(id))))
    setManualPatch({
      tagAdditions: [...savedTags].flatMap(([tag, members]) => [...members].map(item => ({ tag, item }))),
      recipeRewrites: [...existing.values()],
      recipeRemovals: [...removed].filter(id => !collisionRecipes.has(id)),
    })
    setConversions(saved?.customConversions ?? [])
    setFormat(state.format ?? 'datapack')
    setTarget(state.activeTarget ?? state.availableTargets.find(option => option.id !== 'world')?.id ?? 'world')
    setApplied(state)
  }

  useEffect(() => {
    if (!health) return
    const controller = new AbortController()
    setStateError('')
    fetchState(AbortSignal.any([controller.signal, AbortSignal.timeout(30_000)]))
      .then(state => { if (!controller.signal.aborted) hydrate(state) })
      .catch(error => {
        if (!controller.signal.aborted) setStateError(error instanceof Error ? error.message : 'Could not load applied fixes.')
      })
    return () => controller.abort()
  }, [health, stateAttempt])

  const needsSnapshot = tab === 'recipes' || tab === 'collisions' || tab === 'manual'
  useEffect(() => {
    if (!needsSnapshot || !health || liveSnapshot) return
    const controller = new AbortController()
    setSnapshotError('')
    fetchSnapshot(AbortSignal.any([controller.signal, AbortSignal.timeout(30_000)]))
      .then(snapshot => {
        if (!controller.signal.aborted) setLiveSnapshot(snapshot)
      })
      .catch(error => {
        if (!controller.signal.aborted) setSnapshotError(error instanceof Error ? error.message : 'Could not load the registry snapshot.')
      })
    return () => controller.abort()
  }, [needsSnapshot, health, liveSnapshot, snapshotAttempt])

  const snapshot = health ? liveSnapshot : demoSnapshot
  const recipeAssets = useMemo(() => ({
    recipes: new Map(snapshot?.recipes.map(recipe => [recipe.id, recipe])),
    tags: snapshot?.tags ?? {},
  }), [snapshot])
  const tagItems = new Map<string, Set<string>>()
  function addTagItems(tag: string, ids: string[]) {
    tag = tag.replace(/^#/, '')
    const items = tagItems.get(tag) ?? new Set<string>()
    for (const id of ids) items.add(id)
    tagItems.set(tag, items)
  }

  let invalidTag = false
  let invalidOverride = false
  const groups = new Map(report.duplicateGroups.map(group => [group.id, group]))
  function includeGroup(group: AuditReport['duplicateGroups'][number]) {
    const tag = (editedTags[group.id] ?? group.suggestedTag).trim()
    if (!isResourceId(tag)) invalidTag = true
    addTagItems(tag, group.items.map(item => item.id))
    return tag
  }
  for (const finding of report.untaggedLookalikes) {
    if (untagged.selected.has(finding.id)) addTagItems(finding.suggestedTag, [finding.itemId])
  }
  for (const group of report.duplicateGroups) {
    if (!duplicates.selected.has(group.id)) continue
    includeGroup(group)
  }

  for (const finding of report.brokenTags ?? []) {
    if (finding.suggestedBridgeTag && bridges.selected.has(finding.id)) {
      addTagItems(finding.tag, [finding.suggestedBridgeTag])
    }
  }

  for (const { tag, item } of manualPatch.tagAdditions) addTagItems(tag, [item])

  const recipeRemovals = new Set([...removals.selected, ...manualPatch.recipeRemovals])
  const manualRewrites = new Map(manualPatch.recipeRewrites.map(rewrite =>
    [`${rewrite.recipeId} ${rewrite.fromItem}`, rewrite],
  ))
  const manualCounts = new Set(manualPatch.recipeRewrites
    .filter(rewrite => rewrite.outputCountOverride !== null)
    .map(rewrite => rewrite.recipeId))
  const rewrites = new Map<string, PatchPlan['recipeRewrites'][number]>()
  const automaticRecipes = new Set<string>()
  for (const finding of report.hardcodedRecipes) {
    const key = `${finding.recipeId} ${finding.hardcodedItem}`
    if (!recipes.selected.has(finding.id) || recipeRemovals.has(finding.recipeId)) continue
    automaticRecipes.add(finding.recipeId)
    if (manualRewrites.has(key)) continue
    const group = finding.duplicateGroupId ? groups.get(finding.duplicateGroupId) : undefined
    rewrites.set(key, {
      recipeId: finding.recipeId,
      fromItem: finding.hardcodedItem,
      toTag: group ? includeGroup(group) : finding.suggestedTag,
      outputCountOverride: null,
    })
  }
  for (const [key, rewrite] of manualRewrites) {
    if (!recipeRemovals.has(rewrite.recipeId)) rewrites.set(key, { ...rewrite })
  }
  for (const rewrite of rewrites.values()) {
    if (automaticRecipes.has(rewrite.recipeId) && !manualCounts.has(rewrite.recipeId)) {
      const override = overrides[rewrite.recipeId] ?? ''
      if (override && !isPositiveInteger(override)) invalidOverride = true
      rewrite.outputCountOverride = override ? Number(override) : null
    }
  }
  const recipeRewrites = [...rewrites.values()]
  const plan: PatchPlan = {
    mcVersion: report.mcVersion,
    loader: report.loader,
    packName: PACK_NAME,
    tagAdditions: [...tagItems].map(([tag, items]) => ({ tag, items: [...items] })),
    recipeRewrites,
    recipeRemovals: [...recipeRemovals],
    customConversions: conversions,
  }

  const additions = plan.tagAdditions.reduce((count, addition) => count + addition.items.length, 0)
  const total = additions + recipeRewrites.length + plan.recipeRemovals.length + conversions.length
  const invalid = invalidTag ? (showTechnical ? 'Use a namespaced tag such as forge:flour for every selected duplicate group.'
    : 'Open Duplicates and turn on technical details to correct the selected item group.')
    : invalidOverride ? 'Use a positive whole number for how many items the recipe makes.' : ''
  const checkKey = health && !invalid && (additions || recipeRewrites.length || conversions.length)
    ? JSON.stringify(plan) : ''
  const currentCheck = checkKey && planCheck?.key === checkKey ? planCheck : undefined
  const checking = Boolean(checkKey && !currentCheck)
  useEffect(() => {
    if (!checkKey) return
    const controller = new AbortController()
    const timer = window.setTimeout(() => {
      checkPlan(JSON.parse(checkKey) as PatchPlan, AbortSignal.any([controller.signal, AbortSignal.timeout(30_000)]))
        .then(findings => {
          if (!controller.signal.aborted) setPlanCheck({ key: checkKey, findings })
        })
        .catch(error => {
          if (!controller.signal.aborted) setPlanCheck({ key: checkKey, findings: [],
            error: error instanceof Error ? error.message : 'Collision check failed.' })
        })
    }, 250)
    return () => {
      window.clearTimeout(timer)
      controller.abort()
    }
  }, [checkKey, applied])

  const availableTargets = applied?.availableTargets ?? health?.availableTargets ?? []
  const kubejsInstalled = applied?.kubejsInstalled ?? health?.kubejsInstalled
  const effectiveTarget = format === 'kubejs' ? 'kubejs/data' : target
  const applyBlocked = !health ? ''
    : !health.canApply ? 'This Minecraft server has disabled applying patches.'
    : !applied ? 'Load applied fixes before making changes.'
    : format === 'kubejs' && !kubejsInstalled ? 'Install KubeJS to apply this format. Preview and download are available.'
    : !availableTargets.some(option => option.id === effectiveTarget) ? 'Choose an available apply target.'
    : invalid || (!total && !applied.plan ? 'Pick at least one fix above to review & apply'
      : checking ? 'Checking for new recipe conflicts…' : '')
  const counts = {
    untagged: report.summary.untaggedCount,
    recipes: report.summary.hardcodedRecipeCount,
    duplicates: report.summary.duplicateGroupCount,
    collisions: report.summary.collisionCount ?? 0,
    brokenTags: report.summary.brokenTagCount ?? 0,
    wood: report.summary.woodGapCount,
    conversions: conversions.length,
    manual: manualPatch.tagAdditions.length + manualPatch.recipeRewrites.length + manualPatch.recipeRemovals.length,
  }
  const info = panels.find(panel => panel.id === tab)!

  async function openPreview(nextPlan = plan, nextFormat = format) {
    const pending = { format: nextFormat, plan: nextPlan }
    setPreview(pending)
    try {
      const output = health ? await previewRemote(nextFormat, nextPlan) : { files: generateOfflinePreview(nextFormat, nextPlan) }
      setPreview(current => current === pending ? { ...pending, ...output } : current)
    } catch (error) {
      const message = error instanceof Error ? error.message : 'Preview failed.'
      setPreview(current => current === pending ? { ...pending, error: message } : current)
    }
  }

  function clearRecipeRemovals(ids: string[]) {
    const cleared = new Set(ids)
    removals.setSelected(ids, false)
    setManualPatch(previous => ({
      ...previous,
      recipeRemovals: previous.recipeRemovals.filter(id => !cleared.has(id)),
    }))
  }

  function chooseConflictRecipe(keep: string, disable: string) {
    if (!recipeRemovals.has(keep) && recipeRemovals.has(disable)) {
      clearRecipeRemovals([disable])
      return
    }
    clearRecipeRemovals([keep])
    removals.setSelected([disable], true)
  }

  function disableCollidingRecipe(recipeId: string) {
    if (recipeRemovals.has(recipeId)) return
    setManualPatch(previous => ({ ...previous, recipeRemovals: [...previous.recipeRemovals, recipeId] }))
    if (preview) {
      void openPreview({
        ...plan,
        recipeRemovals: [...plan.recipeRemovals, recipeId],
        recipeRewrites: plan.recipeRewrites.filter(rewrite => rewrite.recipeId !== recipeId),
      }, preview.format)
    }
  }

  const collisionStatus = <>
    {checking && <p className="export-status" role="status">Checking for new recipe conflicts…</p>}
    {currentCheck?.error && <p className="export-status export-warning" role="status">
      Could not check for new recipe conflicts. {currentCheck.error}
    </p>}
    <CollisionWarning findings={currentCheck?.findings ?? []} onDisable={disableCollidingRecipe} showTechnical={showTechnical} />
  </>

  function downloadSample() {
    setApplyStatus(null)
    try {
      downloadGeneratedFiles('datapack', PACK_NAME, generateOfflinePreview('datapack', plan))
    } catch (error) {
      setApplyStatus({ text: error instanceof Error ? error.message : 'Could not download the sample datapack.', error: true })
    }
  }

  async function apply(action: 'apply' | 'undo' | 'reset') {
    if (action === 'reset' && !window.confirm('Clear every applied Match & Patch fix and its undo history?')) return
    setApplying(true)
    setApplyStatus(null)
    try {
      const result = action === 'apply' ? await applyRemote(format, effectiveTarget, plan) : await changeAppliedState(action)
      if (!result.ok || !result.reloaded) throw new Error('Minecraft could not reload the patch.')
      const state = await fetchState()
      setApplied(state)
      setLiveSnapshot(null)
      setPlanCheck(undefined)
      if (action !== 'apply') hydrate(state)
      const verification = result.verification
      const counts = verification && [
        [verification.tagAdditions, 'tag additions'],
        [verification.recipeRemovals, 'removals'],
        [verification.recipeRewrites, 'rewrites'],
        [verification.conversions, 'conversions'],
      ] as const
      const issues = [...result.warnings, ...(verification?.unconfirmed ?? [])]
      const verified = counts && counts.map(([count, label]) => `${count.confirmed}/${count.requested} ${label}`).join(', ')
      setApplyStatus({
        text: action === 'reset' ? 'Cleared all applied fixes and reloaded Minecraft.'
          : `Minecraft reloaded. ${verified ? `Confirmed ${verified}.` : 'Restored the previous state.'}`,
        error: issues.length > 0,
        issues,
      })
    } catch (error) {
      setApplyStatus({ text: error instanceof Error ? error.message : 'Apply failed.', error: true })
    } finally {
      setApplying(false)
    }
  }

  if (health?.canApply && !applied) {
    return <main className="connection-message">
      {stateError ? <><p role="alert">{stateError}</p><button className="button" type="button"
        onClick={() => setStateAttempt(value => value + 1)}>Retry applied fixes</button></>
        : <p role="status">Loading applied fixes…</p>}
    </main>
  }

  return <div className="workspace">
    <aside className="sidebar">
      <nav className="tab-list" role="tablist" aria-label="Audit sections" aria-orientation="vertical">
        {panelGroups.map(group => <div className="tab-group" role="group" aria-label={group.title} key={group.title}>
          <div className="rail-heading" aria-hidden="true">{group.title}</div>
          {group.panels.map(panel => <button key={panel.id} id={`tab-${panel.id}`} type="button" role="tab"
            aria-selected={tab === panel.id} aria-controls="audit-panel" tabIndex={tab === panel.id ? 0 : -1}
            onClick={() => setTab(panel.id)}
            onKeyDown={event => {
              const index = panels.indexOf(panel)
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
        </div>)}
      </nav>
      <div className="rail-meta">
        <span>Minecraft {report.mcVersion} · {report.loader}</span>
        {showTechnical && <span>Item tag namespace <code>{report.tagNamespace}</code></span>}
      </div>
    </aside>
    <div className="work-area">
      <main className="main-content">
        {!health && <div className="demo-banner">
          <span className="info-icon" aria-hidden="true">i</span>
          <span><strong>Sample Modpack Preview</strong> — run <code>/mp</code> in Minecraft to scan your own pack</span>
        </div>}
        {report.warnings && report.warnings.length > 0 && <details className="export-status export-warning">
          <summary>{report.warnings.length} registry scan warnings</summary>
          <ul>{report.warnings.map(warning => <li key={warning}>{warning}</li>)}</ul>
        </details>}
        <section className="triage-panel" role="tabpanel" id="audit-panel" aria-labelledby={`tab-${tab}`}>
          <div className="section-heading">
            <div className="section-title"><h2>{info.title}</h2>
              {tab === 'wood' && <span className="chip report-badge">Read-only report</span>}
            </div>
            <p>{info.description}</p>
          </div>
          <LiveIcons.Provider value={Boolean(health)}>
            <RecipeAssets.Provider value={recipeAssets}>
              {tab === 'untagged' && <UntaggedTable findings={report.untaggedLookalikes} showTechnical={showTechnical} {...untagged} />}
              {tab === 'recipes' && <RecipeTable findings={report.hardcodedRecipes} groups={report.duplicateGroups}
                showTechnical={showTechnical} {...recipes} overrides={overrides}
                setOverride={(id, value) => updateField(setOverrides, id, value)} />}
              {tab === 'collisions' && <CollisionTable findings={report.recipeCollisions ?? []} selected={recipeRemovals}
                showTechnical={showTechnical} clearRemovals={clearRecipeRemovals} chooseRecipe={chooseConflictRecipe} />}
              {tab === 'brokenTags' && <BrokenTagTable findings={report.brokenTags ?? []} showTechnical={showTechnical} {...bridges} />}
              {tab === 'duplicates' && <DuplicateTable groups={report.duplicateGroups} showTechnical={showTechnical} {...duplicates} editedTags={editedTags}
                setTag={(id, value) => updateField(setEditedTags, id, value)} />}
              {tab === 'wood' && <CoverageTable matrix={report.woodMatrix} showTechnical={showTechnical} />}
              {tab === 'conversions' && <Conversions conversions={conversions} onChange={setConversions} demo={!health} showTechnical={showTechnical} />}
              {tab === 'manual' && (snapshot
                ? <ManualFix snapshot={snapshot} patch={manualPatch} setPatch={setManualPatch} removedRecipes={recipeRemovals} showTechnical={showTechnical} />
                : snapshotError
                  ? <div className="manual-form"><p className="error-text" role="alert">{snapshotError}</p>
                    <button className="button" type="button" onClick={() => setSnapshotAttempt(previous => previous + 1)}>
                      Retry snapshot
                    </button></div>
                  : <p role="status">Loading the modpack snapshot…</p>)}
            </RecipeAssets.Provider>
          </LiveIcons.Provider>
        </section>
      </main>
      <footer className="export-panel" aria-label="Export and apply">
        {collisionStatus}
        {stateError && <p className="export-status error-text" role="alert">{stateError}{' '}
          <button className="button" type="button" onClick={() => setStateAttempt(value => value + 1)}>Retry applied fixes</button>
        </p>}
        {health && format === 'kubejs' && !kubejsInstalled && <p className="export-status export-warning">{applyBlocked}</p>}
        {health && effectiveTarget === 'world' && <p className="export-status">
          This applies only to the current world{showTechnical && <> at <code>{availableTargets.find(option => option.id === 'world')?.path}</code></>}.
        </p>}
        {health && applied && <div className="export-row">
          {format === 'datapack' ? <label>Apply to{' '}
            <select value={target} onChange={event => setTarget(event.target.value)} disabled={applying}>
              {!availableTargets.some(option => option.id === target) && <option value={target}>Select an available target</option>}
              {availableTargets.map(option => <option key={option.id} value={option.id}>
                {option.label}{showTechnical && option.id !== 'world' ? ` · ${option.path}` : ''}
              </option>)}
            </select>
          </label> : kubejsInstalled && <span>Apply to the whole modpack{showTechnical && ' · KubeJS'}</span>}
          <button className="button" type="button" onClick={() => void apply('undo')} disabled={applying || !applied.canUndo}>Undo Last Apply</button>
          <button className="button" type="button" onClick={() => void apply('reset')} disabled={applying || !applied.plan}>Clear All Applied Fixes</button>
        </div>}
        {(invalid || applyStatus) && <div className={`export-status ${invalid || applyStatus?.error ? 'error-text' : ''}`}
          role={invalid || applyStatus?.error ? 'alert' : 'status'}>
          {invalid || applyStatus?.text}
          {applyStatus?.issues && applyStatus.issues.length > 0 && <details>
            <summary>{applyStatus.issues.length} verification warnings</summary>
            <ul>{applyStatus.issues.map(issue => <li key={issue}>{issue}</li>)}</ul>
          </details>}
        </div>}
        <div className="export-row export-actions">
          <div className="selection-summary" aria-live="polite">
            <div><span className="selection-count">{total}</span> <strong>{total === 1 ? 'fix' : 'fixes'} selected</strong></div>
            {total === 0 && <span id="choose-fix-help">Pick at least one fix above to review &amp; apply</span>}
          </div>
          {showTechnical && <fieldset className="format-switch">
            <legend className="sr-only">Export format</legend>
            <label><input type="radio" name="format" checked={format === 'datapack'} onChange={() => setFormat('datapack')} /><span>Datapack (JSON)</span></label>
            <label><input type="radio" name="format" checked={format === 'kubejs'} onChange={() => setFormat('kubejs')} /><span>KubeJS (.js)</span></label>
          </fieldset>}
          <button className="button preview-button" type="button" onClick={() => void openPreview()}
            disabled={!total || Boolean(invalid)} aria-describedby={!total ? 'choose-fix-help' : undefined}>
            Review changes
          </button>
          {health ? <span className="apply-control" title={applyBlocked || undefined} tabIndex={applyBlocked ? 0 : undefined}
            aria-label={applyBlocked || undefined}>
            <button className="button primary footer-primary" type="button" onClick={() => void apply('apply')}
              disabled={Boolean(applyBlocked) || applying}>
              {applying ? 'Applying…' : 'Apply fixes to my game'}
            </button>
          </span> : <button className="button primary footer-primary" type="button" disabled={!total || Boolean(invalid)}
            aria-describedby={!total ? 'choose-fix-help' : undefined}
            onClick={downloadSample}>
            Download sample Datapack (.zip)
          </button>}
        </div>
      </footer>
    </div>
    {preview && <Preview preview={preview} packName={PACK_NAME} collisionStatus={collisionStatus} onClose={() => setPreview(null)} />}
  </div>
}

export default function App() {
  const [connection, setConnection] = useState<Connection>({ mode: 'loading' })
  const [attempt, setAttempt] = useState(0)
  const [showTechnical, setShowTechnical] = useState(false)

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
      <h1 className="brand"><span className="brand-mark" aria-hidden="true"><i /><i /><i /></span><span>Match &amp; <span>Patch</span></span></h1>
      {connection.mode !== 'loading' && <span className={`connection-badge ${connection.mode}`}>
        <i aria-hidden="true" />{connection.mode === 'live' ? 'Live' : 'Sample'}
      </span>}
      {connection.mode !== 'loading' && connection.report && <Metrics report={connection.report} />}
      <label className="technical-toggle">
        <input type="checkbox" role="switch" aria-label="Show technical details" checked={showTechnical}
          onChange={event => setShowTechnical(event.target.checked)} />
        <span className="technical-label">Show technical details</span>
        <span className="technical-label-short" aria-hidden="true">Details</span>
      </label>
    </header>
    {connection.mode === 'loading' ? <main className="connection-message"><p role="status">Loading modpack audit…</p></main>
      : connection.report ? <AuditWorkspace report={connection.report} showTechnical={showTechnical} health={connection.mode === 'live' ? connection.health : undefined} />
      : <main className="connection-message">
        <h2>Modpack audit unavailable</h2><p role="alert">{connection.mode === 'live' && connection.error}</p>
        <button className="button" type="button" onClick={() => {
          setConnection({ mode: 'loading' })
          setAttempt(previous => previous + 1)
        }}>Retry connection</button>
      </main>}
  </>
}
