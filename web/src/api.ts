import type { AuditReport, ExportFormat, HealthResponse, PatchPlan, RecipeCollisionFinding, RegistrySnapshot } from './types'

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
  if (!Array.isArray(snapshot?.items) || !Array.isArray(snapshot.recipes) ||
      !snapshot.tags || typeof snapshot.tags !== 'object' || Array.isArray(snapshot.tags)) {
    throw new Error('Minecraft returned an invalid registry snapshot.')
  }
  return snapshot
}

export async function previewRemote(format: ExportFormat, plan: PatchPlan) {
  const signal = AbortSignal.timeout(30_000)
  if (format === 'datapack') {
    const { files } = await request<{ files: Record<string, string> }>('/api/preview/datapack', signal, plan)
    return files
  }
  const { filename, content } = await request<{ filename: string; content: string }>('/api/preview/kubejs', signal, plan)
  return { [filename]: content }
}

export async function checkPlan(plan: PatchPlan | null, signal = AbortSignal.timeout(30_000)) {
  if (!plan || (!plan.tagAdditions.length && !plan.recipeRewrites.length && !plan.customConversions.length)) return []
  const { newCollisions } = await request<{ newCollisions: RecipeCollisionFinding[] }>('/api/check-plan', signal, plan)
  return newCollisions
}

export function applyRemote(format: ExportFormat, plan: PatchPlan) {
  return request<{ ok: boolean; writtenFiles: string[]; reloaded: boolean }>(
    '/api/apply', AbortSignal.timeout(60_000), { format, plan },
  )
}
