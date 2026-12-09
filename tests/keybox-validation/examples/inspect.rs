use std::path::Path;
use xec_keybox_validation_tests::validate::validate_file_full_offline;

fn main() -> anyhow::Result<()> {
    let path = std::env::args()
        .nth(1)
        .ok_or_else(|| anyhow::anyhow!("usage: inspect <keybox.xml>"))?;
    let report = validate_file_full_offline(Path::new(&path))?;
    println!("{}", serde_json::to_string_pretty(&report)?);
    if !report.ok {
        anyhow::bail!("{}", report.failure_summary());
    }
    Ok(())
}
