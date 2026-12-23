// ShipCheck test stub: written by ShipCheck from memory of the public Unreal Engine API reference, not checked against it and not from engine source; declarations only (an empty body only where a template needs one).
#pragma once
#include <cstddef>
#include <cstdint>
using int32 = std::int32_t;
using int64 = std::int64_t;
using uint8 = std::uint8_t;
using uint32 = std::uint32_t;
using uint64 = std::uint64_t;
using TCHAR = char16_t;
#define TEXT(Literal) u##Literal
#define INDEX_NONE (-1)
struct FShipCheckStubLogCategory {};
#define DEFINE_LOG_CATEGORY_STATIC(Name, Default, Max) [[maybe_unused]] static constexpr FShipCheckStubLogCategory Name {}
#define UE_LOG(Category, Verbosity, Format, ...) ShipCheckStubLog(Category, Format __VA_OPT__(, ) __VA_ARGS__)
template <typename... Args> void ShipCheckStubLog(const FShipCheckStubLogCategory& Category, const TCHAR* Format, Args... Rest);
const char* ShipCheckStubUtf8(const TCHAR* Text);
const TCHAR* ShipCheckStubTchar(const char* Text);
#define TCHAR_TO_UTF8(Text) ShipCheckStubUtf8(Text)
#define UTF8_TO_TCHAR(Text) ShipCheckStubTchar(Text)
class FString {
public:
	FString();
	FString(const TCHAR* Text);
	const TCHAR* operator*() const;
	bool IsEmpty() const;
	bool Contains(const TCHAR* Text) const;
	FString& operator+=(const FString& Other);
	friend FString operator+(const FString& Left, const FString& Right);
	friend FString operator+(const FString& Left, const TCHAR* Right);
};
class FName {
public:
	FString ToString() const;
};
template <typename T> class TArray {
public:
	const T* begin() const;
	const T* end() const;
	int32 Num() const;
};
template <typename Key, typename Value> class TMap {
public:
	const Value* Find(const Key& Wanted) const;
};
template <typename T> class TSharedRef {
public:
	T& Get() const;
	T* operator->() const;
};
template <typename T> class TSharedPtr {
public:
	TSharedPtr();
	TSharedPtr(const TSharedRef<T>& Other);
	template <typename Derived> TSharedPtr(const TSharedPtr<Derived>& Other);
	bool IsValid() const;
	T* Get() const;
	T* operator->() const;
	void Reset();
};
template <typename T, typename... Args> TSharedRef<T> MakeShared(Args&&... Arguments);
template <typename T> T&& MoveTemp(T& Value);
class FDelegateHandle {};
