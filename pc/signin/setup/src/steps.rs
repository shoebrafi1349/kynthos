//! The order of the work, and how to undo it.

use std::io;

use crate::problem::Problem;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Step {
    /// First, and undone last, and says "no password yet". So a setup that was killed half way shows as partial.
    WriteConfig,
    CopyDll,
    StorePassword,
    /// Says that the password is stored.
    MarkReady,
    RegisterClass,
    /// From here on the sign-in screen loads the DLL. So it comes last, and is undone first.
    ListProvider,
}

pub const STEPS: [Step; 6] = [
    Step::WriteConfig,
    Step::CopyDll,
    Step::StorePassword,
    Step::MarkReady,
    Step::RegisterClass,
    Step::ListProvider,
];

impl Step {
    fn what(self) -> &'static str {
        match self {
            Step::CopyDll => "the program file",
            Step::StorePassword => "the saved password",
            Step::MarkReady => "the note about the password",
            Step::WriteConfig => "the settings",
            Step::RegisterClass => "the Windows registration",
            Step::ListProvider => "the entry on the sign-in screen",
        }
    }
}

pub trait Machine {
    fn apply(&mut self, step: Step) -> io::Result<()>;
    /// Must also work, and do nothing, when the step was never done.
    fn undo(&mut self, step: Step) -> io::Result<()>;
}

/// Does every step. If one fails, all of them are undone, also those of an older installation.
pub fn install(machine: &mut impl Machine) -> Result<(), Problem> {
    // An older version must not be loaded while its parts are being replaced.
    let hidden = machine
        .undo(Step::ListProvider)
        .map_err(|e| (Step::ListProvider, e));
    let done = hidden.and_then(|()| {
        STEPS
            .iter()
            .try_for_each(|step| machine.apply(*step).map_err(|e| (*step, e)))
    });
    let Err((step, error)) = done else {
        return Ok(());
    };
    let why = format!("{} ({error})", step.what());
    match remove(machine) {
        Ok(()) => Err(Problem::Undone(why)),
        Err(Problem::NotClean(left)) => Err(Problem::NotClean(format!(
            "setting up stopped at {why}, and then: {left}"
        ))),
        Err(other) => Err(other),
    }
}

/// Undoes every step, last one first. A failure does not stop the rest.
pub fn remove(machine: &mut impl Machine) -> Result<(), Problem> {
    let left: Vec<String> = STEPS
        .iter()
        .rev()
        .filter_map(|step| {
            let error = machine.undo(*step).err()?;
            Some(format!("{} ({error})", step.what()))
        })
        .collect();
    if left.is_empty() {
        Ok(())
    } else {
        Err(Problem::NotClean(left.join(", ")))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[derive(Default)]
    struct Fake {
        present: Vec<Step>,
        log: Vec<(char, Step)>,
        fail_apply: Option<Step>,
        fail_undo: Option<Step>,
    }

    impl Machine for Fake {
        fn apply(&mut self, step: Step) -> io::Result<()> {
            self.log.push(('+', step));
            // The worst case: it fails after half of the step was done.
            self.present.push(step);
            if self.fail_apply == Some(step) {
                return Err(io::Error::other("no"));
            }
            Ok(())
        }
        fn undo(&mut self, step: Step) -> io::Result<()> {
            self.log.push(('-', step));
            if self.fail_undo == Some(step) {
                return Err(io::Error::other("stuck"));
            }
            self.present.retain(|s| *s != step);
            Ok(())
        }
    }

    #[test]
    fn a_clean_install_lists_the_provider_last() {
        let mut fake = Fake::default();
        assert_eq!(install(&mut fake), Ok(()));
        assert_eq!(fake.present, STEPS);
        assert_eq!(fake.log.last(), Some(&('+', Step::ListProvider)));
    }

    /// Whenever setup is killed, the settings are there as long as anything else is.
    #[test]
    fn a_killed_setup_or_remove_can_be_seen() {
        assert_eq!(STEPS[0], Step::WriteConfig);
        let at = |step| STEPS.iter().position(|s| *s == step).unwrap();
        assert!(at(Step::StorePassword) < at(Step::MarkReady));
        assert!(at(Step::MarkReady) < at(Step::ListProvider));
        let mut fake = Fake {
            present: STEPS.to_vec(),
            ..Fake::default()
        };
        assert_eq!(remove(&mut fake), Ok(()));
        assert_eq!(fake.log.last(), Some(&('-', Step::WriteConfig)));
    }

    #[test]
    fn an_older_install_is_hidden_first() {
        let mut fake = Fake {
            present: STEPS.to_vec(),
            ..Fake::default()
        };
        assert_eq!(install(&mut fake), Ok(()));
        assert_eq!(fake.log[0], ('-', Step::ListProvider));
    }

    #[test]
    fn any_failure_leaves_nothing_behind() {
        for step in STEPS {
            let mut fake = Fake {
                fail_apply: Some(step),
                ..Fake::default()
            };
            let problem = install(&mut fake).unwrap_err();
            assert!(matches!(problem, Problem::Undone(_)), "{problem}");
            assert!(fake.present.is_empty(), "{step:?}");
        }
    }

    #[test]
    fn remove_goes_on_after_a_failure_and_says_what_is_left() {
        let mut fake = Fake {
            present: STEPS.to_vec(),
            fail_undo: Some(Step::RegisterClass),
            ..Fake::default()
        };
        let problem = remove(&mut fake).unwrap_err();
        assert!(problem.to_string().contains("the Windows registration"));
        assert_eq!(fake.present, [Step::RegisterClass]);
        assert_eq!(fake.log[0], ('-', Step::ListProvider));
    }

    #[test]
    fn a_failed_undo_after_a_failed_install_is_told() {
        let mut fake = Fake {
            fail_apply: Some(Step::CopyDll),
            fail_undo: Some(Step::WriteConfig),
            ..Fake::default()
        };
        let text = install(&mut fake).unwrap_err().to_string();
        assert!(
            text.contains("the program file") && text.contains("the settings"),
            "{text}"
        );
    }

    #[test]
    fn remove_works_when_nothing_is_there() {
        assert_eq!(remove(&mut Fake::default()), Ok(()));
    }
}
