import { useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { ArrowRight, BriefcaseBusiness, FileCheck2, MapPin, ShieldCheck, UploadCloud, UserRound } from 'lucide-react';
import { vendorApi } from '../api/vendorApi';
import PasswordInput from '../components/ui/PasswordInput';

const initialForm = {
  fullName: '', email: '', mobileNumber: '', password: '', confirmPassword: '',
  businessAddress: '', city: '', state: '', pincode: '',
  termsAccepted: false, vendorPoliciesAccepted: false,
};

const fileFields = [
  ['profileImage', 'Profile image', false, true],
  ['identityProof', 'Identity proof (Aadhaar or accepted ID)', true, false],
  ['panCard', 'PAN card', true, false],
];
const inputClass = 'w-full rounded-xl border border-slate-200 bg-slate-50 px-3.5 py-3 text-sm text-slate-900 outline-none transition placeholder:text-slate-400 focus:border-orange-500 focus:bg-white focus:ring-2 focus:ring-orange-100';

function Field({ label, name, value, onChange, required = true, type = 'text', className, ...props }) {
  return (
    <label className={className}>
      <span className="mb-1.5 block text-sm font-semibold text-slate-700">{label}{required && ' *'}</span>
      {type === 'password' ? (
        <PasswordInput
          name={name}
          value={value}
          onChange={onChange}
          required={required}
          visibilityLabel={label.toLowerCase()}
          className={inputClass}
          {...props}
        />
      ) : (
        <input
          name={name}
          type={type}
          value={value}
          onChange={onChange}
          required={required}
          className={inputClass}
          {...props}
        />
      )}
    </label>
  );
}

function Section({ title, description, icon: Icon, children }) {
  return (
    <section className="rounded-2xl border border-slate-200 bg-white p-5 shadow-sm sm:p-7">
      <div className="mb-5 flex items-start gap-3 border-b border-slate-100 pb-4">
        <span className="shrink-0 rounded-xl bg-orange-50 p-2.5 text-orange-700"><Icon size={20} aria-hidden="true" /></span>
        <div><h2 className="text-lg font-bold text-slate-900">{title}</h2>
          {description && <p className="mt-1 text-sm text-slate-600">{description}</p>}
        </div>
      </div>
      {children}
    </section>
  );
}

export default function VendorRegister() {
  const navigate = useNavigate();
  const [form, setForm] = useState(initialForm);
  const [files, setFiles] = useState({});
  const [error, setError] = useState('');
  const [loading, setLoading] = useState(false);

  const handleChange = (event) => {
    const { name, value, type, checked } = event.target;
    setForm((current) => ({ ...current, [name]: type === 'checkbox' ? checked : value }));
    setError('');
  };

  const handleFile = (event) => {
    const { name, files: selected } = event.target;
    const file = selected?.[0];
    if (!file) return;
    const imageOnly = name === 'profileImage';
    const supportedType = imageOnly
      ? ['image/png', 'image/jpeg'].includes(file.type)
      : ['application/pdf', 'image/png', 'image/jpeg'].includes(file.type);
    if (!supportedType || file.size > 5 * 1024 * 1024) {
      setError(`${event.target.getAttribute('aria-label') || 'File'} must be a supported ${imageOnly ? 'PNG or JPG image' : 'PDF, PNG, or JPG'} no larger than 5 MB.`);
      setFiles((current) => ({ ...current, [name]: null }));
      event.target.value = '';
      return;
    }
    setFiles((current) => ({ ...current, [name]: file }));
    setError('');
  };

  const handleSubmit = async (event) => {
    event.preventDefault();
    setError('');
    if (!form.termsAccepted || !form.vendorPoliciesAccepted) {
      setError('Please accept the Terms and Conditions and Vendor Policies.');
      return;
    }
    if (form.password.length < 8 || !/[a-z]/.test(form.password) || !/[A-Z]/.test(form.password)
      || !/[0-9]/.test(form.password) || !/[^A-Za-z0-9]/.test(form.password)) {
      setError('Password must be at least 8 characters and include uppercase, lowercase, a number, and a symbol.');
      return;
    }
    if (form.password !== form.confirmPassword) {
      setError('Passwords do not match.');
      return;
    }

    setLoading(true);
    try {
      const payload = new FormData();
      payload.append('application', new Blob([JSON.stringify(form)], { type: 'application/json' }));
      fileFields.forEach(([name]) => {
        if (files[name]) payload.append(name, files[name]);
      });
      const { data } = await vendorApi.register(payload);
      sessionStorage.setItem('vendorApplicationSubmitted', JSON.stringify(data));
      navigate('/vendor/application-submitted', { state: data, replace: true });
    } catch (requestError) {
      setError(requestError?.response?.data?.detail || requestError?.response?.data?.message || 'Could not submit your vendor application. Please try again.');
    } finally {
      setLoading(false);
    }
  };

  return (
    <div className="mx-auto max-w-5xl px-4 py-7 sm:px-6 sm:py-10 lg:px-8">
      <header className="mb-6 overflow-hidden rounded-3xl border-l-4 border-[#FF6B00] bg-[#122039] px-6 py-7 text-white shadow-sm sm:px-9 sm:py-9">
        <div className="flex flex-wrap items-start justify-between gap-5">
          <div>
            <h1 className="text-3xl font-black tracking-tight sm:text-4xl">Vendor registration</h1>
            <p className="mt-3 flex max-w-xl items-start gap-2 text-sm leading-relaxed text-slate-200 sm:text-base">
              <ShieldCheck size={18} className="mt-0.5 shrink-0 text-orange-300" aria-hidden="true" />
              You can sign in after an administrator approves your application.
            </p>
          </div>
          <BriefcaseBusiness size={42} className="hidden rounded-2xl bg-white/10 p-2 text-orange-300 sm:block" aria-hidden="true" />
        </div>
      </header>
      <form onSubmit={handleSubmit} className="space-y-5">
        <Section title="Account details" icon={UserRound}>
          <div className="grid gap-4 sm:grid-cols-2">
            <Field label="Full name" name="fullName" value={form.fullName} onChange={handleChange} autoComplete="name" className="sm:col-span-2" />
            <Field label="Email address" name="email" type="email" value={form.email} onChange={handleChange} autoComplete="email" />
            <Field label="Mobile number" name="mobileNumber" type="tel" value={form.mobileNumber} onChange={handleChange} pattern="^\s*(?:\+?91[ \-]?)?[6-9](?:[ \-]?[0-9]){9}\s*$" title="Enter a valid Indian mobile number" autoComplete="tel" />
            <Field label="Password" name="password" type="password" value={form.password} onChange={handleChange} autoComplete="new-password" aria-describedby="vendor-password-hint" />
            <Field label="Confirm password" name="confirmPassword" type="password" value={form.confirmPassword} onChange={handleChange} autoComplete="new-password" />
            <p id="vendor-password-hint" className="text-xs text-slate-600 sm:col-span-2">Use at least 8 characters with uppercase and lowercase letters, a number, and a symbol.</p>
          </div>
        </Section>

        <Section title="Address details" icon={MapPin}>
          <div className="grid gap-4 sm:grid-cols-3">
            <label className="sm:col-span-3">
              <span className="mb-1.5 block text-sm font-semibold text-slate-700">Address *</span>
              <textarea name="businessAddress" required maxLength={1000} value={form.businessAddress} onChange={handleChange}
                rows={3} autoComplete="street-address" placeholder="Street address and landmark" className={`${inputClass} resize-y`} />
            </label>
            <Field label="City" name="city" value={form.city} onChange={handleChange} autoComplete="address-level2" />
            <Field label="State" name="state" value={form.state} onChange={handleChange} autoComplete="address-level1" />
            <Field label="Pincode" name="pincode" value={form.pincode} onChange={handleChange} inputMode="numeric" autoComplete="postal-code" pattern="[0-9]{6}" title="Enter a six-digit pincode" />
          </div>
        </Section>

        <Section title="Identity documents" icon={FileCheck2} description="Upload files up to 5 MB each. Only authorized administrators can review them.">
          <div className="grid gap-3 sm:grid-cols-3">
          {fileFields.map(([name, label, required, imageOnly]) => (
            <label key={name} className="relative flex min-w-0 cursor-pointer flex-col rounded-xl border border-dashed border-slate-300 bg-slate-50 p-4 transition hover:border-orange-400 hover:bg-orange-50/50 focus-within:ring-2 focus-within:ring-orange-500">
              <span className="mb-3 text-orange-700"><UploadCloud size={22} aria-hidden="true" /></span>
              <span className="text-sm font-bold text-slate-900">{label}{required ? ' *' : ' (optional)'}</span>
              <span id={`${name}-formats`} className="mt-1 text-xs text-slate-500">{imageOnly ? 'PNG or JPG' : 'PDF, PNG, or JPG'}</span>
              <input
                type="file"
                name={name}
                required={required}
                aria-label={label}
                aria-describedby={`${name}-formats`}
                accept={imageOnly ? 'image/png,image/jpeg' : 'application/pdf,image/png,image/jpeg'}
                onChange={handleFile}
                className="absolute inset-0 h-full w-full cursor-pointer opacity-0"
              />
              <span className="mt-3 truncate text-xs font-bold text-orange-800" aria-live="polite">
                {files[name] ? files[name].name : 'Choose file'}
              </span>
            </label>
          ))}
          </div>
        </Section>

        <section className="space-y-3 rounded-2xl border border-slate-200 bg-white p-5 sm:p-7">
          <label className="flex items-start gap-3 text-sm text-slate-600">
            <input type="checkbox" name="termsAccepted" checked={form.termsAccepted} onChange={handleChange} className="mt-1 accent-[#FF6B00]" />
            <span>I accept the Terms and Conditions.</span>
          </label>
          <label className="flex items-start gap-3 text-sm text-slate-600">
            <input type="checkbox" name="vendorPoliciesAccepted" checked={form.vendorPoliciesAccepted} onChange={handleChange} className="mt-1 accent-[#FF6B00]" />
            <span>I agree to follow SmartRide Vendor Policies.</span>
          </label>
          {error && <div role="alert" className="rounded-xl border border-red-200 bg-red-50 px-4 py-3 text-sm text-red-700">{error}</div>}
          <div className="flex flex-col-reverse gap-3 pt-2 sm:flex-row sm:items-center sm:justify-between">
            <p className="text-sm text-slate-500">Already applied? <Link to="/vendor/login" className="font-semibold text-[#D95400]">Vendor login</Link></p>
            <button type="submit" disabled={loading} className="inline-flex items-center justify-center gap-2 rounded-xl bg-[#B54600] px-6 py-3 font-bold text-white transition hover:bg-[#963A00] disabled:cursor-not-allowed disabled:opacity-60">
              {loading ? 'Submitting application…' : 'Submit application'} <ArrowRight size={17} aria-hidden="true" />
            </button>
          </div>
        </section>
      </form>
    </div>
  );
}
