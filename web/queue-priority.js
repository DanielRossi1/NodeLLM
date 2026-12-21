// Queue detail text for a job's priority: the level is the primary information, the raw weight and the aging bonus are secondary.
const LEVELS = { LOW: 'Low', NORMAL: 'Normal', HIGH: 'High' };
// Same rule as the node (PriorityLevel.combined): a weight is endpoint level + client level, 100 being two NORMAL levels.
const levelOf = weight => weight < 100 ? 'LOW' : weight > 100 ? 'HIGH' : 'NORMAL';

export function priorityText(job) {
  if (job.master) return 'Master';
  const weight = Number(job.priority);
  if (!Number.isFinite(weight)) return '—';
  const level = LEVELS[job.priorityLevel] ? job.priorityLevel : levelOf(weight);
  const aging = Number(job.agingBonus) > 0 ? ` (aging +${job.agingBonus})` : '';
  return `${LEVELS[level]} · weight ${weight}${aging}`;
}
