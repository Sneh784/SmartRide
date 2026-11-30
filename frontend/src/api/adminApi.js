import axios from 'axios';

const configuredBase = import.meta.env.VITE_API_BASE_URL || 'http://localhost:8080/api/v1';
const apiRoot = configuredBase.replace(/\/v1\/?$/, '').replace(/\/$/, '');
const client = axios.create({ baseURL: `${apiRoot}/admin`, timeout: 20000, headers: { 'Content-Type': 'application/json' } });

client.interceptors.request.use((config) => {
  if (!config.url?.endsWith('/auth/login')) {
    const token = localStorage.getItem('smartRideToken');
    if (token) config.headers.Authorization = `Bearer ${token}`;
  }
  return config;
});

export const adminApi = {
  login: (payload) => client.post('/auth/login', payload),
  dashboard: (period = 'month') => client.get('/dashboard', { params: { period } }),
  users: (role, params = {}) => client.get(`/users/${role}`, { params }),
  setUserStatus: (role, id, payload) => client.patch(`/users/${role}/${id}/status`, payload),
  retryApprovalEmail: (role, id) => client.post(`/users/${role}/${id}/approval-email/retry`),
  driverApplications: (params = {}) => client.get('/drivers', { params }),
  reactivateDriver: (id) => client.put(`/drivers/${id}/reactivate`),
  deleteDriver: (id) => client.delete(`/drivers/${id}`),
  driverDocument: (id, type) => client.get(`/drivers/${id}/documents/${type}`, { responseType: 'blob' }),
  vendorApplications: (params = {}) => client.get('/vendors', { params }),
  vendorApplication: (id) => client.get(`/vendors/${id}`),
  vendorVehicles: (applicationId, params = {}) => client.get(`/vendors/${applicationId}/vehicles`, { params }),
  approveVendor: (id) => client.put(`/vendors/${id}/approve`),
  retryVendorApprovalEmail: (id) => client.put(`/vendors/${id}/approval-email/retry`),
  rejectVendor: (id, payload) => client.put(`/vendors/${id}/reject`, payload),
  suspendVendor: (id, payload = {}) => client.put(`/vendors/${id}/suspend`, payload),
  deleteVendor: (id) => client.delete(`/vendors/${id}`),
  vendorDocument: (id) => client.get(`/vendors/documents/${id}`, { responseType: 'blob' }),
  vehicles: (params = {}) => client.get('/vehicles', { params }),
  eligibleVehicleVendors: () => client.get('/vehicles/eligible-vendors'),
  vehicle: (id) => client.get(`/vehicles/${id}`),
  createVehicle: (payload, vendorId) => client.post('/vehicles', payload, { params: { vendorId } }),
  updateVehicle: (id, payload) => client.put(`/vehicles/${id}`, payload),
  vehicleMedia: (id) => client.get(`/vehicles/${id}/media`),
  uploadVehicleMedia: (id, formData) => client.post(`/vehicles/${id}/media`, formData, {
    headers: { 'Content-Type': 'multipart/form-data' }, timeout: 120000,
  }),
  vehicleMediaFile: (id, mediaId) => client.get(`/vehicles/${id}/media/${mediaId}`, { responseType: 'blob' }),
  deleteVehicleMedia: (id, mediaId) => client.delete(`/vehicles/${id}/media/${mediaId}`),
  setVehicleStatus: (id, payload) => client.patch(`/vehicles/${id}/status`, payload),
  bookings: (params = {}) => client.get('/bookings', { params }),
  payments: (params = {}) => client.get('/payments', { params }),
  kyc: () => client.get('/kyc'),
  kycDocument: (customerId, documentCategory) => client.get(`/customers/${customerId}/kyc/${documentCategory}/document`, { responseType: 'blob' }),
  support: (params = {}) => client.get('/support', { params }),
  setSupportStatus: (id, payload) => client.patch(`/support/${id}/status`, payload),
  notifications: () => client.get('/notifications'),
  markNotificationRead: (id) => client.patch(`/notifications/${id}/read`),
  reports: (period) => client.get('/reports', { params: { period } }),
  profile: () => client.get('/settings/profile'),
  updateProfile: (payload) => client.put('/settings/profile', payload),
  settings: () => client.get('/settings'),
  saveSetting: (key, value) => client.put(`/settings/${key}`, { value }),
  changePassword: (payload) => client.put('/settings/password', payload),
  setApprovedDriverFleet: (managerId, driverId) => client.post(`/fleet-manager-access/${managerId}/drivers/${driverId}`),
  configureFleetVendor: (managerId, vendorId) => client.put(`/fleet-manager-access/${managerId}/vendors/${vendorId}`),
  fleetManagerAccess: () => client.get('/fleet-manager-access'),
};
