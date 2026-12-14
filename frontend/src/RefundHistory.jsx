import { useEffect, useState } from "react";

export default function RefundHistory({ api }) {
  const [refunds, setRefunds] = useState([]);
  const [error, setError] = useState("");

  useEffect(() => {
    api.get("/refunds?page=0&size=20")
      .then((response) => setRefunds(response.data.content))
      .catch(() => setError("Unable to load refund history"));
  }, [api]);

  return (
    <section className="panel">
      <div className="eyebrow">REFUNDS</div>
      <h2>Refund history</h2>
      {error && <div className="error">{error}</div>}
      {!error && refunds.map((refund) => (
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
      {!error && refunds.length === 0 && (
        <p className="muted">No refund requests yet.</p>
      )}
    </section>
  );
}
