
/

Ask AI
Community
API Status
API Pricing
Sign Up

API Reference
Introduction
Authentication
Access to Beta APIs
Meta Prompt Guide
Endpoints

Speech to Text
POST
REST
WSS
WebSocket
POST
Batch - Initiate Job
POST
Batch - Upload Files
POST
Batch - Start Job
GET
Batch - Get Status
POST
Batch - Download Results

Speech to Text Translate

Text to Speech
POST
REST
WSS
WebSocket

Text Processing

Chat Completion

Document Intelligence
Endpoints
Text to Speech
WebSocket

Copy page

WSS
wss://api.sarvam.ai/text-to-speech/ws
Handshake
URL	wss://api.sarvam.ai/text-to-speech/ws
Method	GET
Status	101 Switching Protocols
Try it
Messages

{ "type": "config", "data": { "target_language_code": "bn-IN", "speaker": "anushka" } }
Configure Connection

{
  "type": "config",
  "data": {
    "target_language_code": "bn-IN",
    "speaker": "anushka"
  }
}

{ "type": "audio", "data": { "content_type": "content_type", "audio": "audio" } }
Audio Output

{
  "type": "audio",
  "data": {
    "content_type": "content_type",
    "audio": "audio"
  }
}
WebSocket channel for real-time TTS synthesis.

Note: This API Reference page is provided for informational purposes only. The Try It playground may not provide the best experience for streaming audio. For optimal streaming performance, please use the SDK or implement your own WebSocket client.

Model-Specific Notes:

bulbul:v2: Supports pitch, loudness, pace (0.3-3.0). Default sample rate: 22050 Hz.
bulbul:v3-beta: Does NOT support pitch/loudness. Pace range: 0.5-2.0. Supports temperature parameter. Default sample rate: 24000 Hz. Preprocessing is always enabled.
Handshake
WSS
wss://api.sarvam.ai/text-to-speech/ws

Headers
Api-Subscription-Key
string
Required
API subscription key for authentication
Query parameters
model
enum
Optional
Defaults to bulbul:v2
Text to speech model to use.

bulbul:v2 (default): Standard TTS model with pitch/loudness support
bulbul:v3-beta: Advanced model with temperature control (no pitch/loudness)
Allowed values:
bulbul:v2
bulbul:v3-beta
send_completion_event
enum
Optional
Defaults to true
Enable completion event notifications when TTS generation finishes. When set to true, an event message will be sent when the final audio chunk has been generated.
Allowed values:
true
false
Send
Configure Connection
object
Required
Send initial configuration for text-to-speech streaming


Hide 2 properties
type
enum
Required
Allowed values:
config
data
object
Required

Hide 13 properties
target_language_code

enum
Required
The language of the text in BCP-47 format


Search...

bn-IN
en-IN
gu-IN
hi-IN
kn-IN
ml-IN
mr-IN
od-IN
pa-IN
ta-IN
te-IN
speaker

enum
Required
Defaults to anushka
The speaker voice to be used for the output audio.

Model Compatibility:

bulbul:v2: anushka (default), abhilash, manisha, vidya, arya, karun, hitesh
bulbul:v3-beta: aditya (default), ritu, priya, neha, rahul, pooja, rohan, simran, kavya, amit, dev, ishita, shreya, ratan, varun, manan, sumit, roopa, kabir, aayan, shubh, ashutosh, advait, amelia, sophia
Note: Speaker selection must match the chosen model version.


Show 32 enum values
model

enum
Optional
Defaults to bulbul:v2
Specifies the model to use for text-to-speech conversion.

bulbul:v2 (default): Standard TTS model with pitch/loudness support
bulbul:v3-beta: Advanced model with temperature control (no pitch/loudness)
Allowed values:
bulbul:v2
bulbul:v3-beta
pitch

double
Optional
-1-1
Defaults to 0
Controls the pitch of the audio. Lower values result in a deeper voice, while higher values make it sharper. The suitable range is between -0.75 and 0.75. Default is 0.0.

Note: NOT supported for bulbul:v3-beta. Will be ignored if provided.

pace

double
Optional
0.3-3
Defaults to 1
Controls the speed of the audio. Lower values result in slower speech, while higher values make it faster. Default is 1.0.

Model-specific ranges:

bulbul:v2: 0.3 to 3.0
bulbul:v3-beta: 0.5 to 2.0
loudness

double
Optional
0.1-3
Defaults to 1
Controls the loudness of the audio. Lower values result in quieter audio, while higher values make it louder. The suitable range is between 0.3 and 3.0. Default is 1.0.

Note: NOT supported for bulbul:v3-beta. Will be ignored if provided.

temperature

double
Optional
0.01-1
Defaults to 0.6
Controls the randomness of the output. Lower values make the output more focused and deterministic, while higher values make it more random. The suitable range is between 0.01 and 1.0. Default is 0.6.

Note: Only supported for bulbul:v3-beta. Will be ignored for bulbul:v2.

speech_sample_rate

enum
Optional
Specifies the sample rate of the output audio. Supported values are 8000, 16000, 22050, 24000 Hz.

Model-specific defaults:

bulbul:v2: 22050 Hz
bulbul:v3-beta: 24000 Hz
Allowed values:
8000
16000
22050
24000
enable_preprocessing

boolean
Optional
Defaults to false
Controls whether normalization of English words and numeric entities (e.g., numbers, dates) is performed. Set to true for better handling of mixed-language text.

Model-specific defaults:

bulbul:v2: false (optional)
bulbul:v3-beta: Always enabled (cannot be disabled)
output_audio_codec

enum
Optional
Defaults to mp3
Audio codec (currently supports MP3 only, optimized for real-time playback)


Show 8 enum values
output_audio_bitrate

enum
Optional
Defaults to 128k
Audio bitrate (choose from 5 supported bitrate options)

Allowed values:
32k
64k
96k
128k
192k
min_buffer_size

integer
Optional
30-200
Defaults to 50
Minimum character length that triggers buffer flushing for TTS model processing
max_chunk_length

integer
Optional
50-500
Defaults to 150
Maximum length for sentence splitting (adjust based on content length)

OR
Send Text
object
Required
Send text chunk for speech synthesis

Hide 2 properties
type
enum
Required
Allowed values:
text
data
object
Required

Hide 1 properties
text

string
Required
1-2500 characters
OR
Flush Signal
object
Required
Send signal to end text streaming.

Hide 1 properties
type
enum
Required
Defaults to flush
Allowed values:
flush
OR
Ping Signal
object
Required
Send ping signal to keep the TTS WebSocket connection alive.

Hide 1 properties
type
enum
Required
Defaults to ping
Allowed values:
ping
Receive
Audio Output
object
Required
Receive audio chunks from the TTS WebSocket.

Hide 2 properties
type
enum
Required
Allowed values:
audio
data
object
Required

Hide 3 properties
content_type

string
Required
MIME type of the audio content (e.g., ‘audio/mp3’, ‘audio/wav’)

audio

string
Required
format: "base64"
Base64-encoded audio data ready for playback or download

request_id

string
Optional
Unique identifier for the request
OR
Event Notification
object
Required
Receive completion event notifications from the TTS WebSocket (if send_completion_event is enabled)


Hide 2 properties
type
enum
Required
Message type identifier for events
Allowed values:
event
data
object
Required

Hide 3 properties
event_type

enum
Required
Type of event that occurred
Allowed values:
final
message

string
Optional
Human-readable description of the event

timestamp

datetime
Optional
ISO 8601 timestamp when the event occurred
OR
Error Response
object
Required
Receive error messages from the TTS WebSocket

Hide 2 properties
type
enum
Required
Allowed values:
error
data
object
Required

Hide 4 properties
message

string
Required
code

integer
Optional
Optional error code for programmatic error handling
details

map from strings to any
Optional
Additional error details and context information
request_id

string
Optional
Unique identifier for the request