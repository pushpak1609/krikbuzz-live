import type { BallEvent } from '../types/match';

export interface BallOverGroup {
  key: string;
  cycle: number;
  innings: number;
  over: number;
  balls: BallEvent[];
  totalKnownInOver: number;
  runs: number;
  wickets: number;
}

/**
 * Groups balls (ordered newest-first by seq) into contiguous over groups keyed
 * by (cycle, innings, over). `allBalls` is used to report how many balls of a
 * partially truncated over are currently loaded.
 */
export function groupBallsByOver(
  visibleBalls: BallEvent[],
  allBalls: BallEvent[],
): BallOverGroup[] {
  const countsByOver = new Map<string, number>();
  for (const ball of allBalls) {
    const key = `${ball.cycle}:${ball.innings}:${ball.over}`;
    countsByOver.set(key, (countsByOver.get(key) ?? 0) + 1);
  }

  const groups: BallOverGroup[] = [];
  for (const ball of visibleBalls) {
    const key = `${ball.cycle}:${ball.innings}:${ball.over}`;
    const lastGroup = groups[groups.length - 1];
    if (!lastGroup || lastGroup.key !== key) {
      groups.push({
        key,
        cycle: ball.cycle,
        innings: ball.innings,
        over: ball.over,
        balls: [ball],
        totalKnownInOver: countsByOver.get(key) ?? 1,
        runs: ball.runs + ball.extras,
        wickets: ball.isWicket ? 1 : 0,
      });
    } else {
      lastGroup.balls.push(ball);
      lastGroup.runs += ball.runs + ball.extras;
      if (ball.isWicket) {
        lastGroup.wickets += 1;
      }
    }
  }

  return groups;
}
