import { useEffect, useState } from "react";

export default function AdminRecords({ api }) {
  const [records, setRecords] = useState(null);
  const [error, setError] = useState("");

  useEffect(() => {
    Promise.all([
      api.get("/admin/refunds?page=0&size=10"),
      api.get("/admin/audit"),
    ])
      .then(([refunds, audit]) => {
        setRecords({ refunds: refunds.data.content, audit: audit.data });
      })
      .catch(() => setError("Unable to load refund and audit records"));
  }, [api]);

  if (error) {
    return <div className="error">{error}</div>;
  }
  if (!records) {
    return <p className="muted">Loading administrator records…</p>;
  }

  return (
    <>
      <section className="panel">
        <div className="eyebrow">REFUNDS</div>
        <h2>Recent refund records</h2>
        {records.refunds.map((refund) => (
          <article className="transaction" key={refund.id}>
            <div>
              <strong>{refund.amount} USD</strong>
              <small>Payment {refund.paymentId.slice(0, 8)}</small>
            </div>
            <span className={`status ${refund.status.toLowerCase()}`}>
              {refund.status}
            </span>
          </article>
        ))}
        {records.refunds.length === 0 && (
          <p className="muted">No refund records yet.</p>
        )}
      </section>

      <section className="panel">
        <div className="eyebrow">AUDIT</div>
        <h2>Recent administrative activity</h2>
        {records.audit.map((entry) => (
          <article className="transaction" key={entry.id}>
            <div>
              <strong>{entry.action.replaceAll("_", " ")}</strong>
              <small>{new Date(entry.createdAt).toLocaleString()}</small>
              <small>{entry.details}</small>
            </div>
          </article>
        ))}
        {records.audit.length === 0 && (
          <p className="muted">No audit activity yet.</p>
        )}
      </section>
    </>
  );
}
