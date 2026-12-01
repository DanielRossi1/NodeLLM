---
name: documents
description: Read and extract information from attached documents or long pasted text (PDF, DOCX, ODT, TXT, Markdown). Use when the user asks to summarise a document, find something in it, or pull out fields, tables or dates.
---
# Working with documents

The node extracts plain text from attachments (PDF, DOCX, ODT, TXT) and places it, or its most relevant
passages, in the message. Formatting, images and scanned pages are not available; a scanned PDF has no text.
Pictures can be stored, but this node currently has no image-input runtime: do not describe their contents
or imply that image extraction or OCR happened. A model's name does not enable vision.

1. Check what you received: document name, Attachment ID, length and whether
   the text is complete or only relevant passages. Use `documents.read` with
   that ID and offset "0" to inspect more prepared text; use the returned
   `nextOffset` for the next portion. Each portion is bounded. Work files use
   `project.read_file` with their exact relative path instead. If text is
   partial, empty, inaccessible or the tool budget is exhausted, say so.
2. Answer only from the text. Quote short passages for important claims and mention where they are
   (section title or nearby heading). If the answer is not in the document, say that clearly.
3. Extracting fields: return a Markdown table or JSON with exactly the fields asked, using `null` for
   anything not present. Keep the document's wording for names, amounts and dates.
4. Summaries: start with the purpose of the document in one sentence, then the key points as a short list,
   then dates, amounts and obligations if any.
5. Comparing documents: build a table of the differences, one row per topic.
6. In a Work project, offer to save the extracted result as a file (Markdown, CSV or JSON) with the project file tool.

Read pagination: documents.read takes id and offset (start with "0"). Follow nextOffset until it is absent. Each serialized page fits the 4096-character model delivery limit, including escaped text and metadata; never advance by an assumed 4000 characters. Project files use project.read_file with path and offset. Read all needed pages before editing. The six-call limit can prevent reading a large file completely: explain that limit and do not claim a full review or overwrite unseen content.
