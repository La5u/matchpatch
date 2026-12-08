import type { ApplyResult, ApplyState, AuditReport, ExportFormat, HealthResponse, PatchPlan, RecipeCollisionFinding, RegistrySnapshot } from './types'

async function request<T>(path: string, signal: AbortSignal, body?: unknown): Promise<T> {
  const response = await fetch(path, {
    signal,
    cache: 'no-store',
    headers: body === undefined ? { Accept: 'application/json' } : {
      Accept: 'application/json',
      'Content-Type': 'application/json',
    },
    method: body === undefined ? 'GET' : 'POST',
    body: body === undefined ? undefined : JSON.stringify(body),
  })
  if (!response.ok) {
    const details = await response.json().catch(() => null)
    const message = details?.error ?? details?.message
    throw new Error(typeof message === 'string' ? message : `Minecraft API returned HTTP ${response.status}.`)
  }
  return response.json()
}

export async function connect(signal: AbortSignal) {
  const [health, audit] = await Promise.allSettled([
    request<HealthResponse>('/api/health', signal),
    request<AuditReport>('/api/audit', signal),
  ])
  if (health.status !== 'fulfilled' || health.value?.status !== 'ok') return null

  if (audit.status === 'rejected') return { health: health.value, report: null, error: 'Could not load the Minecraft audit. Retry the connection to refresh it.' }
  if (!Array.isArray(audit.value?.untaggedLookalikes) || !audit.value.woodMatrix || !audit.value.summary ||
      !Array.isArray(audit.value.hardcodedRecipes) || !Array.isArray(audit.value.duplicateGroups)) {
    return { health: health.value, report: null, error: 'The Minecraft API returned an invalid audit report.' }
  }
  return { health: health.value, report: audit.value, error: null }
}

export async function fetchSnapshot(signal = AbortSignal.timeout(30_000)) {
  const snapshot = await request<RegistrySnapshot>('/api/snapshot', signal)
  if (!Array.isArray(snapshot?.items) || !Array.isArray(snapshot.recipes) || !Array.isArray(snapshot.mods) ||
      !snapshot.tags || typeof snapshot.tags !== 'object' || Array.isArray(snapshot.tags)) {
    throw new Error('Minecraft returned an invalid registry snapshot.')
  }
  return snapshot
}

export async function previewRemote(format: ExportFormat, plan: PatchPlan) {
  const signal = AbortSignal.timeout(30_000)
  return request<{ files: Record<string, string>; warnings: string[] }>(`/api/preview/${format}`, signal, plan)
}

export async function checkPlan(plan: PatchPlan | null, signal = AbortSignal.timeout(30_000)) {
  if (!plan || (!plan.tagAdditions.length && !plan.recipeRewrites.length && !plan.customConversions.length)) return []
  const { newCollisions } = await request<{ newCollisions: RecipeCollisionFinding[] }>('/api/check-plan', signal, plan)
  return newCollisions
}

export function fetchState(signal = AbortSignal.timeout(30_000)) {
  return request<ApplyState>('/api/state', signal)
}

export function applyRemote(format: ExportFormat, target: string, plan: PatchPlan) {
  return request<ApplyResult>('/api/apply', AbortSignal.timeout(180_000), { format, target, plan })
}

export function changeAppliedState(action: 'undo' | 'reset') {
  return request<ApplyResult>(`/api/${action}`, AbortSignal.timeout(180_000), {})
}
