export const SELF_DRIVE = 'WITHOUT_DRIVER';
export const WITH_DRIVER = 'WITH_DRIVER';
export const modes = { [SELF_DRIVE]: 'Self-drive', [WITH_DRIVER]: 'With driver' };

export function rentalRate(vehicle, mode) {
  const dailyRate = vehicle.dailyrate ?? vehicle.dailyRate ?? vehicle.daily_rate;
  const driverRate = vehicle.withdriverrate ?? vehicle.withDriverRate ?? vehicle.with_driver_rate;
  return Number((mode === WITH_DRIVER ? driverRate ?? dailyRate : dailyRate) ?? 0);
}

export function rentalModes(vehicle) {
  return [
    (vehicle.withoutdriveravailable ?? vehicle.withoutDriverAvailable) !== false && SELF_DRIVE,
    (vehicle.withdriveravailable ?? vehicle.withDriverAvailable) !== false &&
      ((vehicle.withdriveravailable ?? vehicle.withDriverAvailable) ||
        Number(vehicle.withdriverrate ?? vehicle.withDriverRate ?? vehicle.with_driver_rate) > 0) && WITH_DRIVER,
  ].filter((mode) => mode && rentalRate(vehicle, mode) > 0);
}

export function canRequestRental(vehicle) {
  return String(vehicle.availabilitystatus ?? vehicle.availabilityStatus ?? '').toUpperCase() === 'AVAILABLE'
    && String(vehicle.operationalstatus ?? vehicle.operationalStatus ?? '').toUpperCase() !== 'INACTIVE';
}

export const rentalMoney = (amount) => new Intl.NumberFormat('en-IN', {
  style: 'currency', currency: 'INR', minimumFractionDigits: 0, maximumFractionDigits: 2,
}).format(amount);

export const vehicleName = (vehicle) => vehicle.title || vehicle.name
  || [vehicle.brand, vehicle.model].filter(Boolean).join(' ') || 'Vehicle rental';

export const vehicleLocation = (vehicle) => [...new Set([vehicle.city, vehicle.location].filter(Boolean))].join(', ');

export const rentalButton = 'inline-flex items-center justify-center gap-2 rounded-xl bg-[#FF6B00] px-5 py-3 text-sm font-bold text-white hover:bg-[#E85D00] disabled:cursor-not-allowed disabled:opacity-50';
export const rentalCard = 'rounded-3xl border border-slate-200 bg-white p-5 sm:p-7';
