package io.github.hhenson.hgl.lexer;

import com.intellij.lexer.FlexLexer;
import com.intellij.psi.tree.IElementType;

import static com.intellij.psi.TokenType.BAD_CHARACTER;
import static com.intellij.psi.TokenType.WHITE_SPACE;
import static io.github.hhenson.hgl.psi.HglTypes.*;

/* Lexical forms from the pinned source-text.md. */
%%

%{
  public _HglLexer() { this((java.io.Reader) null); }
%}

%public
%class _HglLexer
%implements FlexLexer
%function advance
%type IElementType
%unicode


NEWLINE = \r\n | \r | \n
WHITE_SPACE = [ \t]+
LINE_COMMENT = "#" [^\r\n]*
// TST-12: `expect_error` is the characters of one line comment. Any category
// word lexes; the annotator checks it against the diagnostic catalog. A line
// that has no such form stays a line comment, by the longer match.
GAP = [ \t]*
EXPECT_ERROR = "#" {GAP} "expect-error" "(" {GAP} [A-Za-z_] [A-Za-z0-9_\-]* {GAP} "," {GAP} \" ( [^\"\\\r\n] | \\ [^\r\n] )* \" {GAP} ")" {GAP}
BLOCK_COMMENT = "/*" ( [^*] | \*+ [^*/] )* \*+ "/"
UNTERMINATED_BLOCK_COMMENT = "/*" ( [^*] | \*+ [^*/] )* \**

IDENTIFIER_CONTINUE = [A-Za-z0-9_]
IDENTIFIER = [A-Za-z_] {IDENTIFIER_CONTINUE}*
DIGITS = [0-9] ( _? [0-9] )*
EXPONENT = [eE] [+-]? {DIGITS}
FLOAT_LITERAL = {DIGITS} "." {DIGITS} {EXPONENT}? | {DIGITS} {EXPONENT}
INT_LITERAL = {DIGITS} | 0x[0-9a-fA-F](_?[0-9a-fA-F])* | 0b[01](_?[01])*

// A number directly followed by a letter is a duration literal candidate.
// The valid shape is checked here; any other digit/letter run (`5min`,
// `1e5m`, `2x`) is one bad token, as in the compiler.
DURATION_PART = {DIGITS} ( "." {DIGITS} )? ( "ms" | "us" | "d" | "h" | "m" | "s" )
DURATION_LITERAL = {DURATION_PART}+
TENOR_YEAR = {DIGITS}"Y"
TENOR_MONTH = {DIGITS}"M"
TENOR_WEEK = {DIGITS}"W"
TENOR_DAY = {DIGITS}"D"
TENOR_LITERAL = {TENOR_YEAR}{TENOR_MONTH}?{TENOR_WEEK}?{TENOR_DAY}? | {TENOR_MONTH}{TENOR_WEEK}?{TENOR_DAY}? | {TENOR_WEEK}{TENOR_DAY}? | {TENOR_DAY} | {DIGITS}"B"
NUMBER_RUN = [0-9] ( {IDENTIFIER_CONTINUE} | "." [0-9] )*

// LEX-25: an escape is skipped whole, as in STRING_LITERAL, so `\"""` is text and does not close the block.
TEXT_BLOCK_UNIT = [^\"\\] | \\ [^]
TEXT_BLOCK = \"\"\" ( {TEXT_BLOCK_UNIT} | \" {TEXT_BLOCK_UNIT} | \"\" {TEXT_BLOCK_UNIT} )* \"\"\"
// LEX-15: CR, LF and CRLF all end an ordinary string, escaped or not. An
// unclosed string keeps a trailing `\` before the break (LEX-2, LEX-26 does not apply inside a string).
STRING_LITERAL = \" ( [^\"\\\r\n] | \\ [^\r\n] )* \\? \"?

// LEX-11/12: a zone follows a clock directly or after an offset. The compiler validates field values.
CLOCK_MINUTES = [0-9]{2} ":" [0-9]{2}
CLOCK_SECONDS = {CLOCK_MINUTES} ":" [0-9]{2} ( "." [0-9]{1,6} )?
CLOCK = {CLOCK_MINUTES} | {CLOCK_SECONDS}
SHORT_OFFSET = [+-] [0-9]{2}
OFFSET_MINUTES = {SHORT_OFFSET} ":" [0-9]{2}
OFFSET = "Z" | {SHORT_OFFSET} | {OFFSET_MINUTES}
// LEX-12: the lexer takes zone characters and `/` between the brackets; the
// compiler checks the name's components with the value.
ZONE_CHARACTER = [A-Za-z0-9_+./\-]
ZONE = "[" {ZONE_CHARACTER}* "]"
DATE = [0-9]{4} "-" [0-9]{2} "-" [0-9]{2}
DATETIME_PREFIX = "@" {DATE} "T"
LOCAL_DATETIME = {DATETIME_PREFIX} {CLOCK}
DATE_OR_TIME = "@" ( {DATE} | {CLOCK} {ZONE}? ) | {LOCAL_DATETIME} {OFFSET}? {ZONE}?
ZONE_AT = "@" {ZONE}
// LEX-18: `@[` begins a temporal attempt. A malformed one runs to the first `]`
// on its physical line, or else through its zone characters.
MALFORMED_ZONE_AT = "@[" ( [^\]\r\n]* "]" | {ZONE_CHARACTER}* )
TEMPORAL_RUN = ( {IDENTIFIER_CONTINUE} | ":" )*
// Recover incomplete clocks through colons. For a complete clock, the literal,
// colon lookahead and suffix rules precede this fallback and win equal-length matches.
MALFORMED_TEMPORAL = ( [0-9] | {DATE} [tT] ) {TEMPORAL_RUN}
OVERLONG_OFFSET = [+-] ( [0-9]{3} | [0-9]{2} ":" [0-9]{3} ) {TEMPORAL_RUN}

// Only a clock without seconds or a short offset can take another colon field.
COLON_FIELD_PREFIX = ( "@" | {DATETIME_PREFIX} ) {CLOCK_MINUTES} | {LOCAL_DATETIME} {SHORT_OFFSET}
MISSING_COLON_FIELD = ! ( !{TEMPORAL_RUN} | [0-9]{2} {TEMPORAL_RUN} )
TEMPORAL_BEFORE_COLON = "@" ( {DATE} | {CLOCK_SECONDS} | {CLOCK} {ZONE} )
                      | {DATETIME_PREFIX} {CLOCK_SECONDS}
                      | {LOCAL_DATETIME} ( "Z" | {OFFSET_MINUTES} | {OFFSET}? {ZONE} )


%%

<YYINITIAL> {
  "\\" [ \t]* {NEWLINE} { return WHITE_SPACE; }
  {WHITE_SPACE}                  { return WHITE_SPACE; }
  {NEWLINE}                      { return NEWLINE; }
  {EXPECT_ERROR}                 { return EXPECT_ERROR; }
  {LINE_COMMENT}                 { return LINE_COMMENT; }
  {BLOCK_COMMENT}                { return yytext().toString().startsWith("/**") && yylength() >= 5 ? DOC_COMMENT : BLOCK_COMMENT; }
  {UNTERMINATED_BLOCK_COMMENT}   { return BLOCK_COMMENT; }

  // Hard reserved words: LEX-9 and LEX-10.
  "module"                       { return MODULE_KW; }
  "part"                         { return PART_KW; }
  "use"                          { return USE_KW; }
  "as"                           { return AS_KW; }
  "export"                       { return EXPORT_KW; }
  "abstract"                     { return ABSTRACT_KW; }
  "impl"                         { return IMPL_KW; }
  "instantiate"                  { return INSTANTIATE_KW; }
  "operator"                     { return OPERATOR_KW; }
  "fn"                           { return FN_KW; }
  "struct"                       { return STRUCT_KW; }
  "requires"                     { return REQUIRES_KW; }
  "is"                           { return IS_KW; }
  "let"                          { return LET_KW; }
  "var"                          { return VAR_KW; }
  "state"                        { return STATE_KW; }
  "cache"                        { return CACHE_KW; }
  "inject"                       { return INJECT_KW; }
  "return"                       { return RETURN_KW; }
  "if"                           { return IF_KW; }
  "else"                         { return ELSE_KW; }
  "switch"                       { return SWITCH_KW; }
  "start"                        { return START_KW; }
  "when"                         { return WHEN_KW; }
  "stop"                         { return STOP_KW; }
  "for"                          { return FOR_KW; }
  "while"                        { return WHILE_KW; }
  "yield"                        { return YIELD_KW; }
  "test"                         { return TEST_KW; }
  "assert"                       { return ASSERT_KW; }
  "raises"                       { return RAISES_KW; }
  "eval"                         { return EVAL_KW; }
  "true"                         { return TRUE_KW; }
  "false"                        { return FALSE_KW; }
  "null"                         { return NULL_KW; }
  "bool"                         { return BOOL_KW; }
  "i64"                          { return I64_KW; }
  "f64"                          { return F64_KW; }
  "str"                          { return STR_KW; }
  "date"                         { return DATE_KW; }
  "time"                         { return TIME_KW; }
  "datetime"                     { return DATETIME_KW; }
  "duration"                     { return DURATION_KW; }
  "civil_datetime"               { return CIVIL_DATETIME_KW; }
  "zoned_datetime"               { return ZONED_DATETIME_KW; }
  "zoned_time"                   { return ZONED_TIME_KW; }
  "timezone"                     { return TIMEZONE_KW; }

  "enum" { return ENUM_KW; }
  "bytes" { return BYTES_KW; }
  "any" { return ANY_KW; }
  "atomic" { return ATOMIC_KW; }
  "tuple" { return TUPLE_KW; }
  "list" { return LIST_KW; }
  "set" { return SET_KW; }
  "dict" { return DICT_KW; }
  "rolling_window" { return ROLLING_WINDOW_KW; }
  "endpoint" { return ENDPOINT_KW; }
  "tenor" { return TENOR_KW; }
  "result" { return RESULT_KW; }
  "run" { return RUN_KW; }
  "ref" { return REF_KW; }
  "signal" { return SIGNAL_KW; }
  "delta" { return DELTA_KW; }
  "error" { return ERROR_KW; }
  "_" { return PLACEHOLDER; }
  {IDENTIFIER}                   { return IDENTIFIER; }

  {FLOAT_LITERAL}                { return FLOAT_LITERAL; }
  {INT_LITERAL}                  { return INT_LITERAL; }
  {DURATION_LITERAL}|{TENOR_LITERAL} { return TEMPORAL_LITERAL; }
  // LEX-8/18: keep a suffix attached even after a signed exponent.
  {NUMBER_RUN}|{FLOAT_LITERAL}{IDENTIFIER_CONTINUE}+ { return BAD_CHARACTER; }
  // Extra offset digits leave the sign available as an operator.
  {LOCAL_DATETIME} / {OVERLONG_OFFSET} { return TEMPORAL_LITERAL; }
  {DATE_OR_TIME}|{ZONE_AT}       { return TEMPORAL_LITERAL; }
  // Keep a punctuation colon after a complete literal ahead of suffix recovery.
  {TEMPORAL_BEFORE_COLON} / ":" {TEMPORAL_RUN} { return TEMPORAL_LITERAL; }
  {COLON_FIELD_PREFIX} / ":" {MISSING_COLON_FIELD} { return TEMPORAL_LITERAL; }
  {DATE_OR_TIME}{IDENTIFIER_CONTINUE}{TEMPORAL_RUN} { return BAD_CHARACTER; }
  {ZONE_AT}{IDENTIFIER_CONTINUE}+ { return BAD_CHARACTER; }
  {MALFORMED_ZONE_AT}            { return BAD_CHARACTER; }
  "@" {MALFORMED_TEMPORAL}        { return BAD_CHARACTER; }
  {TEXT_BLOCK} { return STRING_LITERAL; }
  {STRING_LITERAL}               { return STRING_LITERAL; }

  "?" { return QUESTION; }
  "<=>" { return SPACESHIP; }
  "//=" { return FLOOR_SLASH_EQ; }
  "%=" { return PERCENT_EQ; }
  "::"                           { return COLONCOLON; }
  ":"                            { return COLON; }
  "->"                           { return ARROW; }
  "-="                           { return MINUS_EQ; }
  "-"                            { return MINUS; }
  "=>"                           { return FAT_ARROW; }
  "=="                           { return EQEQ; }
  "="                            { return EQ; }
  "+="                           { return PLUS_EQ; }
  "+"                            { return PLUS; }
  "*="                           { return STAR_EQ; }
  "*"                            { return STAR; }
  "//"                           { return FLOOR_SLASH; }
  "/="                           { return SLASH_EQ; }
  "/"                            { return SLASH; }
  "!="                           { return NEQ; }
  "!"                            { return BANG; }
  "<="                           { return LE; }
  "<"                            { return LT; }
  ">="                           { return GE; }
  ">"                            { return GT; }
  "&&"                           { return ANDAND; }
  "||"                           { return OROR; }
  "("                            { return LPAREN; }
  ")"                            { return RPAREN; }
  "{"                            { return LBRACE; }
  "}"                            { return RBRACE; }
  "["                            { return LBRACKET; }
  "]"                            { return RBRACKET; }
  ","                            { return COMMA; }
  "..<"                          { return RANGE; }
  "..."                          { return ELLIPSIS; }
  "."                            { return DOT; }
  "%"                            { return PERCENT; }
  ";"                            { return SEMICOLON; }
  "@"                            { return AT; }

  // LEX-16: a byte order mark at the start of the file is not source; anywhere else it is a stray character.
  \uFEFF                         { return zzStartRead == 0 ? WHITE_SPACE : BAD_CHARACTER; }

  [^]                            { return BAD_CHARACTER; }
}
