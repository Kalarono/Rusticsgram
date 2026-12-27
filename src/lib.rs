#[cfg(any(test, target_os = "android"))]
#[macro_use]
mod language;
#[cfg(any(test, target_os = "android"))]
mod engine;
#[cfg(any(test, target_os = "android"))]
mod model;

#[cfg(target_os = "android")]
mod android;
