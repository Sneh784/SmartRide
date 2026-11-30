import axiosInstance from './axiosInstance';

const configuredBase = import.meta.env.VITE_API_BASE_URL || 'http://localhost:8080/api/v1';
const apiRoot = configuredBase.replace(/\/v1\/?$/, '').replace(/\/$/, '');
const driverClient = axiosInstance.create({ baseURL: `${apiRoot}/driver` });

driverClient.interceptors.request.use((config) => {
  if (/\/auth\/register\/?$/.test(config.url || '')) {
    delete config.headers.Authorization;
    return config;
  }

  const token = localStorage.getItem('smartRideToken');
  if (token) config.headers.Authorization = `Bearer ${token}`;
  return config;
});

export const driverApi = {
  profile: () => driverClient.get('/profile'),
  photo: () => driverClient.get('/profile/photo', { responseType: 'blob' }),
  bookings: () => driverClient.get('/bookings'),
  tripDetails: (id, signal) => driverClient.get(`/bookings/${id}`, { signal }),
  tripVendorPhoto: (id, signal) => driverClient.get(`/bookings/${id}/vendor-photo`, { signal, responseType: 'blob' }),
  respondToAssignment: (id, decision, reason) => driverClient.put(`/assignments/${id}/response`, { decision, reason }),
  updateTrip: (id, finished) => driverClient.put(`/bookings/${id}/trip/${finished ? 'finish' : 'start'}`),
  vehicleCategories: () => driverClient.get('/auth/vehicle-categories'),
  apply: (formData) => driverClient.post('/auth/register', formData),
  list: (params = {}) => axiosInstance.get('/drivers', { params }),
  getById: (id) => axiosInstance.get(`/drivers/${id}`),
  assignments: () => axiosInstance.get('/drivers/assignments'),
};
