/**
 * Space-Saving heavy hitters (Metwally et al.): keeps at most `capacity` counters, so memory is bounded no
 * matter how many distinct identities are throttled. Counts of the true top items are exact or slightly
 * over-estimated, never under-estimated; that's the right bias for "who's being blocked most".
 */
export class SpaceSaving {
  private readonly counts = new Map<string, number>();

  constructor(private readonly capacity: number) {}

  add(item: string, weight = 1): void {
    const current = this.counts.get(item);
    if (current !== undefined) {
      this.counts.set(item, current + weight);
      return;
    }
    if (this.counts.size < this.capacity) {
      this.counts.set(item, weight);
      return;
    }
    let minItem: string | undefined;
    let min = Infinity;
    for (const [key, count] of this.counts) {
      if (count < min) {
        min = count;
        minItem = key;
      }
    }
    this.counts.delete(minItem!);
    this.counts.set(item, min + weight);
  }

  entries(): IterableIterator<[string, number]> {
    return this.counts.entries();
  }

  get size(): number {
    return this.counts.size;
  }
}
