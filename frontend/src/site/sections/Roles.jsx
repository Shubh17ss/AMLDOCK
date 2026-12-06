const ROLES = [
  {
    name: 'Agents and their assistants',
    lead: 'Start the file where the listing starts.',
    points: [
      'Record the property and the client',
      'Upload identity documents, or capture them with a phone camera',
      'Keep working the file until it is verified',
      'Hear by email when the status changes',
    ],
  },
  {
    name: 'Compliance, branch admins and sales managers',
    lead: 'Review with the whole file in front of you.',
    points: [
      'Build the ownership structure and check each owner against their documents',
      'Set the risk rating, or override it with a reason',
      'Put a listing on hold or send it back to New',
      'Verify, which saves a numbered version',
    ],
  },
  {
    name: 'Auditors and finance',
    lead: 'See what you need to, and no more.',
    points: [
      'Auditors read everything and change nothing',
      'Finance keeps the fund transaction register',
      'Both see the management report for their branches',
    ],
  },
];

export function Roles() {
  return (
    <section className="site-section">
      <div className="site-wrap">
        <div className="site-head">
          <h2 className="site-h2" style={{ maxWidth: '16em' }}>One file, worked on by the people responsible for it.</h2>
        </div>
        <div className="site-roles">
          {ROLES.map((r) => (
            <div key={r.name} className="site-role">
              <h3 className="site-h3">{r.name}</h3>
              <p className="site-body">{r.lead}</p>
              <ul>{r.points.map((p) => <li key={p}>{p}</li>)}</ul>
            </div>
          ))}
        </div>
      </div>
    </section>
  );
}
