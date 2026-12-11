//! Host harness for the production configuration file operations.
#![cfg(test)]

mod defs {
    pub const MODULE_CONFIG_DIR: &str = "module_configs";
    pub const PERSIST_CONFIG_NAME: &str = "persist.config";
    pub const TEMP_CONFIG_NAME: &str = "tmp.config";
}

mod module {
    pub fn validate_module_id(id: &str) -> anyhow::Result<()> {
        anyhow::ensure!(id == "sample_module", "unexpected test module");
        Ok(())
    }
}

mod utils {
    pub fn ensure_dir_exists(path: impl AsRef<std::path::Path>) -> anyhow::Result<()> {
        Ok(std::fs::create_dir_all(path)?)
    }
}

#[allow(dead_code)]
#[path = "../../userspace/ksud/src/module_config.rs"]
mod module_config;

use module_config::{
    ConfigType, clear_all_temp_configs, clear_module_configs, load_config, set_config_value,
};
use std::sync::Barrier;

#[test]
fn concurrent_updates_preserve_both_config_files() {
    let sandbox = tempfile::tempdir().unwrap();
    let original_dir = std::env::current_dir().unwrap();
    std::env::set_current_dir(sandbox.path()).unwrap();
    let types = [ConfigType::Persist, ConfigType::Temp];

    // Run both config kinds through the same module directory. Each write
    // touches a different key, so every accepted update must survive.
    let result = std::panic::catch_unwind(|| {
        const WRITERS_PER_TYPE: usize = 8;
        let start = Barrier::new(WRITERS_PER_TYPE * types.len());
        std::thread::scope(|scope| {
            let mut jobs = Vec::new();
            for kind in types {
                for index in 0..WRITERS_PER_TYPE {
                    let start = &start;
                    jobs.push(scope.spawn(move || {
                        start.wait();
                        set_config_value("sample_module", &format!("key{index}"), "value", kind)
                    }));
                }
            }
            for job in jobs {
                job.join().unwrap().unwrap();
            }
        });
        for kind in types {
            let config = load_config("sample_module", kind).unwrap();
            assert_eq!(config.len(), WRITERS_PER_TYPE);
            assert!(config.values().all(|value| value == "value"));
        }
        clear_all_temp_configs().unwrap();
        assert!(
            load_config("sample_module", ConfigType::Temp)
                .unwrap()
                .is_empty()
        );
        assert_eq!(
            load_config("sample_module", ConfigType::Persist)
                .unwrap()
                .len(),
            WRITERS_PER_TYPE
        );
        clear_module_configs("sample_module").unwrap();
        assert!(
            load_config("sample_module", ConfigType::Persist)
                .unwrap()
                .is_empty()
        );
    });
    std::env::set_current_dir(original_dir).unwrap();
    result.unwrap();
}
