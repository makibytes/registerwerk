import { FormControl, FormGroup } from '@angular/forms';
import { describe, expect, it } from 'vitest';
import { issueSizeInWholeUnits } from './issuance-size.validator';

function group(issueSize: number | null, denomination: number | null) {
  return new FormGroup({ issueSize: new FormControl(issueSize), denomination: new FormControl(denomination) });
}

describe('issueSizeInWholeUnits', () => {
  it('accepts a whole number of units and an empty issue size', () => {
    expect(issueSizeInWholeUnits(group(1_000_000, 1000))).toBeNull();
    expect(issueSizeInWholeUnits(group(10_000, 1))).toBeNull();
    expect(issueSizeInWholeUnits(group(null, null))).toBeNull();
  });

  it('needs a denomination as soon as there is an issue size', () => {
    expect(issueSizeInWholeUnits(group(10_000, null))).toEqual({ denominationRequired: true });
  });

  it('refuses a fractional number of units', () => {
    expect(issueSizeInWholeUnits(group(10_500, 1000))).toEqual({ notWholeUnits: true });
  });

  it('is not fooled by floating point (0.3 / 0.1)', () => {
    expect(issueSizeInWholeUnits(group(0.3, 0.1))).toBeNull();
  });
});
