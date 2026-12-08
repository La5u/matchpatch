export function humanize(value: string) {
  return value.replace(/[_-]/g, ' ').replace(/^./, char => char.toUpperCase())
}

export function displayName(id: string) {
  return humanize(id.split(':').at(-1)!.split('/').at(-1)!).replace(/\b\w/g, char => char.toUpperCase())
}
