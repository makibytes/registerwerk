import { AbstractControl, ValidationErrors, ValidatorFn } from '@angular/forms';

/**
 * The issue size is a money amount and the register counts whole units, so a denomination is needed and
 * the issue size must be a whole number of them (the backend refuses anything else).
 */
export const issueSizeInWholeUnits: ValidatorFn = (group: AbstractControl): ValidationErrors | null => {
  const issueSize = group.get('issueSize')?.value as number | null;
  const denomination = group.get('denomination')?.value as number | null;
  if (!issueSize) return null;
  if (!denomination || denomination <= 0) return { denominationRequired: true };
  const units = Math.round((issueSize / denomination) * 1e6) / 1e6;
  return Number.isInteger(units) ? null : { notWholeUnits: true };
};
