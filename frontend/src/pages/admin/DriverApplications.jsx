import { useCallback, useEffect, useRef, useState } from 'react';
import { ArrowDownToLine, CircleAlert, LoaderCircle, Search, Trash2 } from 'lucide-react';
import { adminApi } from '../../api/adminApi';

function Status({ value }) {
  const status = String(value || 'UNKNOWN').toUpperCase();
  const style = status === 'APPROVED' ? 'bg-emerald-50 text-emerald-700'
    : status === 'REJECTED' || status === 'SUSPENDED' ? 'bg-red-50 text-red-700'
      : 'bg-amber-50 text-amber-800';
  return <span className={`inline-block max-w-full rounded-full px-2.5 py-1 text-xs font-bold ${style}`}>{status}</span>;
}

function DriverCell({ label, children, className = '' }) {
  return <td role="cell" className={`block min-w-0 text-slate-700 [overflow-wrap:anywhere] 2xl:table-cell 2xl:px-3 2xl:py-4 ${className}`}>
    <span aria-hidden="true" className="mb-1 block text-xs font-semibold text-slate-500 2xl:hidden">{label}</span>
    {children}
  </td>;
}

function RejectionDialog({ name, onCancel, onConfirm, busy }) {
  const [reason, setReason] = useState('');

  return (
    <div className="fixed inset-0 z-[70] flex items-center justify-center bg-slate-950/50 p-4">
      <form onSubmit={(event) => { event.preventDefault(); onConfirm(reason); }} className="w-full max-w-md rounded-2xl bg-white p-6 shadow-xl">
        <h2 className="text-lg font-bold text-slate-900">Reject {name}&apos;s application?</h2>
        <p className="mt-1 text-sm text-slate-500">A reason is required and will be recorded in the admin audit log.</p>
        <textarea
          required
          minLength={3}
          maxLength={1000}
          value={reason}
          onChange={(event) => setReason(event.target.value)}
          rows={4}
          className="mt-4 w-full rounded-xl border border-slate-200 p-3 text-sm outline-none focus:border-[#FF6B00]"
          placeholder="Explain why this application is rejected"
        />
        <div className="mt-4 flex justify-end gap-2">
          <button type="button" onClick={onCancel} disabled={busy} className="rounded-lg border border-slate-200 px-4 py-2 text-sm font-semibold">Cancel</button>
          <button disabled={busy} className="rounded-lg bg-red-600 px-4 py-2 text-sm font-bold text-white disabled:opacity-60">
            {busy ? 'Rejecting…' : 'Confirm rejection'}
          </button>
        </div>
      </form>
    </div>
  );
}

function DeleteDriverDialog({ driver, error, busy, onCancel, onConfirm }) {
  const dialog = useRef(null);
  useEffect(() => {
    const element = dialog.current;
    element.showModal();
    return () => element.close();
  }, []);

  return <dialog ref={dialog} aria-labelledby="delete-driver-title" aria-describedby="delete-driver-description"
    onCancel={(event) => { event.preventDefault(); if (!busy) onCancel(); }}
    className="m-auto w-11/12 max-w-md rounded-2xl border border-slate-200 bg-white p-0 text-slate-900 shadow-2xl backdrop:bg-slate-950/50">
    <form onSubmit={(event) => { event.preventDefault(); if (!busy) onConfirm(); }} aria-busy={busy}>
      <div className="space-y-3 p-6">
        <span className="inline-flex rounded-xl bg-red-50 p-3 text-red-700"><Trash2 size={22} aria-hidden="true" /></span>
        <h2 id="delete-driver-title" className="text-xl font-bold">Delete {driver.name}?</h2>
        <p id="delete-driver-description" className="text-sm text-slate-600">
          This removes the driver from Driver Management and disables their account. Existing records are retained.
        </p>
        <p className="break-words rounded-xl bg-slate-50 px-4 py-3 text-sm font-semibold">{driver.application_number}</p>
        {error && <p role="alert" className="rounded-lg bg-red-50 p-3 text-sm text-red-700">{error}</p>}
      </div>
      <div className="flex justify-end gap-2 border-t border-slate-100 bg-slate-50 px-6 py-4">
        <button type="button" onClick={onCancel} disabled={busy} className="rounded-lg border border-slate-200 bg-white px-4 py-2 text-sm font-semibold hover:bg-slate-100 disabled:opacity-60">Cancel</button>
        <button disabled={busy} className="rounded-lg bg-red-700 px-4 py-2 text-sm font-bold text-white hover:bg-red-800 disabled:opacity-60">{busy ? 'Deleting…' : 'Delete driver'}</button>
      </div>
    </form>
  </dialog>;
}

export default function DriverApplications() {
  const [applications, setApplications] = useState([]);
  const [search, setSearch] = useState('');
  const [status, setStatus] = useState('PENDING');
  const [loading, setLoading] = useState(true);
  const [actionLoading, setActionLoading] = useState(false);
  const [error, setError] = useState('');
  const [actionError, setActionError] = useState('');
  const [rejecting, setRejecting] = useState(null);
  const [deleting, setDeleting] = useState(null);
  const [message, setMessage] = useState('');

  const loadApplications = useCallback(async () => {
    setLoading(true);
    setError('');
    try {
      const { data } = await adminApi.driverApplications({ status, search });
      setApplications(data || []);
    } catch (requestError) {
      setError(requestError?.response?.data?.message || requestError?.response?.data?.detail || 'Could not load driver applications.');
    } finally {
      setLoading(false);
    }
  }, [search, status]);

  useEffect(() => {
    let active = true;
    adminApi.driverApplications({ status, search })
      .then(({ data }) => {
        if (active) {
          setApplications(data || []);
          setError('');
        }
      })
      .catch((requestError) => {
        if (active) {
          setError(requestError?.response?.data?.message || requestError?.response?.data?.detail || 'Could not load driver applications.');
        }
      })
      .finally(() => {
        if (active) setLoading(false);
      });

    return () => { active = false; };
  }, [search, status]);

  const updateApplication = async (action, success) => {
    setActionLoading(true);
    setActionError('');
    setMessage('');
    try {
      await action();
      setRejecting(null);
      setDeleting(null);
      setMessage(success);
      await loadApplications();
    } catch (requestError) {
      setActionError(requestError?.response?.data?.message || requestError?.response?.data?.detail || 'Could not update the driver application.');
    } finally {
      setActionLoading(false);
    }
  };

  const setApplicationStatus = (application, nextStatus, reason) =>
    updateApplication(() => adminApi.setUserStatus('DRIVER', application.id, { status: nextStatus, reason }), '');

  const downloadDocument = async (application, type) => {
    setActionError('');
    try {
      const { data } = await adminApi.driverDocument(application.id, type);
      const extension = data.type === 'application/pdf' ? 'pdf' : data.type === 'image/png' ? 'png' : 'jpg';
      const url = URL.createObjectURL(data);
      const link = document.createElement('a');
      link.href = url;
      link.download = `driver-${application.id}-${type.toLowerCase()}.${extension}`;
      document.body.appendChild(link);
      link.click();
      link.remove();
      window.setTimeout(() => URL.revokeObjectURL(url), 1000);
    } catch (requestError) {
      setActionError(requestError?.response?.data?.message || 'Could not download the selected document.');
    }
  };

  return (
    <div>
      <div className="mb-6 flex flex-col gap-4 sm:flex-row sm:items-end sm:justify-between">
        <div>
          <p className="text-xs font-bold uppercase tracking-[.16em] text-[#D95400]">SmartRide administration</p>
          <h1 className="mt-1 text-2xl font-extrabold text-slate-900 sm:text-3xl">Driver applications</h1>
          <p className="mt-2 text-sm text-slate-500">Verify driving credentials. Approved active drivers enter the eligible pool automatically.</p>
        </div>
        <div className="flex min-w-0 flex-col gap-2 sm:flex-row">
          <label className="flex items-center gap-2 rounded-xl border border-slate-200 bg-white px-3 py-2">
            <Search size={17} className="text-slate-400" aria-hidden="true" />
            <input aria-label="Search driver applications" value={search} onChange={(event) => setSearch(event.target.value)} placeholder="Search name, email or license" className="w-full min-w-0 text-sm outline-none" />
          </label>
          <select aria-label="Driver status" value={status} onChange={(event) => setStatus(event.target.value)} className="rounded-xl border border-slate-200 bg-white px-3 py-2 text-sm">
            <option value="PENDING">Pending</option>
            <option value="">All statuses</option>
            <option value="APPROVED">Approved</option>
            <option value="REJECTED">Rejected</option>
            <option value="SUSPENDED">Suspended</option>
          </select>
        </div>
      </div>

      {(error || (actionError && !deleting)) && (
        <div role="alert" className="mb-4 flex items-center gap-2 rounded-xl border border-red-200 bg-red-50 p-3 text-sm text-red-700">
          <CircleAlert size={17} aria-hidden="true" />
          {error || actionError}
        </div>
      )}
      {message && <p role="status" className="mb-4 rounded-xl bg-emerald-50 p-3 text-sm font-semibold text-emerald-800">{message}</p>}

      {loading ? (
        <div className="flex min-h-40 items-center justify-center gap-2 text-sm text-slate-500">
          <LoaderCircle className="animate-spin" size={19} aria-hidden="true" />Loading driver applications…
        </div>
      ) : applications.length === 0 ? (
        <div className="rounded-2xl border border-dashed border-slate-300 bg-white p-12 text-center text-sm text-slate-500">
          No driver applications match these filters.
        </div>
      ) : (
        <div className="2xl:rounded-2xl 2xl:border 2xl:border-slate-200 2xl:bg-white 2xl:shadow-sm">
          <table role="table" aria-label="Driver applications" className="block w-full text-left text-sm 2xl:table 2xl:table-fixed">
            <thead role="rowgroup" className="sr-only bg-slate-50 text-xs uppercase tracking-wide text-slate-500 2xl:not-sr-only">
              <tr role="row">
                {[
                  ['Applicant', 'w-[12%]'], ['Contact', 'w-[17%]'], ['Location', 'w-[10%]'],
                  ['License', 'w-[10%]'], ['Experience', 'w-[8%]'], ['Vehicle categories', 'w-[11%]'],
                  ['Documents', 'w-[11%]'], ['Status', 'w-[9%]'], ['Review', 'w-[12%]'],
                ].map(([heading, width]) => (
                  <th key={heading} role="columnheader" scope="col" className={`px-3 py-3 font-bold [overflow-wrap:anywhere] ${width}`}>{heading}</th>
                ))}
              </tr>
            </thead>
            <tbody role="rowgroup" className="grid gap-3 2xl:table-row-group 2xl:divide-y 2xl:divide-slate-100">
              {applications.map((application) => {
                const currentStatus = String(application.status || '').toUpperCase();
                return (
                  <tr key={application.id} role="row" className="grid grid-cols-2 gap-4 rounded-2xl border border-slate-200 bg-white p-4 align-top shadow-sm sm:grid-cols-3 2xl:table-row 2xl:border-0 2xl:p-0 2xl:shadow-none 2xl:hover:bg-slate-50/70">
                    <DriverCell label="Applicant" className="col-span-2 border-b border-slate-100 pb-3 sm:col-span-3 2xl:border-0">
                      <p className="font-semibold text-slate-900">{application.name}</p>
                      <p className="mt-1 text-xs text-slate-500">{application.application_number}</p>
                    </DriverCell>
                    <DriverCell label="Contact">
                      <p>{application.email}</p>
                      <p className="mt-1">{application.phone}</p>
                    </DriverCell>
                    <DriverCell label="Location">{application.city}, {application.state}</DriverCell>
                    <DriverCell label="License">
                      <p>{application.license_number}</p>
                      <p className="mt-1 text-xs text-slate-500">Expires {application.license_expiry_date}</p>
                    </DriverCell>
                    <DriverCell label="Experience">{application.experience_years} years</DriverCell>
                    <DriverCell label="Vehicle categories">{application.vehicle_categories}</DriverCell>
                    <DriverCell label="Documents">
                      <div className="flex flex-col items-start gap-2">
                        {application.profile_photo_original_name && (
                          <button onClick={() => downloadDocument(application, 'PHOTO')} className="inline-flex items-center gap-1 text-xs font-bold text-[#B54700] hover:underline">
                            <ArrowDownToLine size={14} aria-hidden="true" />Profile photo
                          </button>
                        )}
                        <button onClick={() => downloadDocument(application, 'LICENSE')} className="inline-flex items-center gap-1 text-xs font-bold text-[#B54700] hover:underline">
                          <ArrowDownToLine size={14} aria-hidden="true" />Driving license
                        </button>
                        <button onClick={() => downloadDocument(application, 'IDENTITY')} className="inline-flex items-center gap-1 text-xs font-bold text-[#B54700] hover:underline">
                          <ArrowDownToLine size={14} aria-hidden="true" />Identity proof
                        </button>
                      </div>
                    </DriverCell>
                    <DriverCell label="Status"><Status value={application.status} /></DriverCell>
                    <DriverCell label="Review" className="col-span-2 border-t border-slate-100 pt-3 sm:col-span-3 2xl:border-0">
                      <div className="flex flex-wrap gap-2">
                        {currentStatus === 'PENDING' && (
                          <button disabled={actionLoading} onClick={() => setApplicationStatus(application, 'APPROVED')} className="rounded-lg bg-emerald-50 px-2.5 py-1.5 text-xs font-bold text-emerald-700 disabled:opacity-60">
                            Approve
                          </button>
                        )}
                        {currentStatus === 'SUSPENDED' && (
                          <button disabled={actionLoading} onClick={() => updateApplication(() => adminApi.reactivateDriver(application.id), 'Driver reactivated.')} className="rounded-lg bg-emerald-50 px-2.5 py-1.5 text-xs font-bold text-emerald-700 disabled:opacity-60">
                            Reactivate
                          </button>
                        )}
                        {currentStatus === 'PENDING' && (
                          <button disabled={actionLoading} onClick={() => setRejecting(application)} className="rounded-lg bg-red-50 px-2.5 py-1.5 text-xs font-bold text-red-700 disabled:opacity-60">
                            Reject
                          </button>
                        )}
                        {currentStatus === 'APPROVED' && (
                          <button disabled={actionLoading} onClick={() => setApplicationStatus(application, 'SUSPENDED')} className="rounded-lg bg-slate-100 px-2.5 py-1.5 text-xs font-bold text-slate-700 disabled:opacity-60">
                            Suspend
                          </button>
                        )}
                        <button type="button" disabled={actionLoading} onClick={() => { setActionError(''); setDeleting(application); }}
                          aria-label={`Delete driver ${application.name}`} className="inline-flex items-center gap-1 rounded-lg border border-red-200 bg-white px-2.5 py-1.5 text-xs font-bold text-red-700 hover:bg-red-50 disabled:opacity-60">
                          <Trash2 size={14} aria-hidden="true" />Delete
                        </button>
                      </div>
                      {application.approval_reason && <p className="mt-2 max-w-48 text-xs text-slate-500">{application.approval_reason}</p>}
                    </DriverCell>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      )}

      {rejecting && (
        <RejectionDialog
          name={rejecting.name}
          busy={actionLoading}
          onCancel={() => setRejecting(null)}
          onConfirm={(reason) => setApplicationStatus(rejecting, 'REJECTED', reason)}
        />
      )}
      {deleting && <DeleteDriverDialog driver={deleting} error={actionError} busy={actionLoading}
        onCancel={() => { setDeleting(null); setActionError(''); }}
        onConfirm={() => updateApplication(() => adminApi.deleteDriver(deleting.id), 'Driver deleted.')} />}
    </div>
  );
}
