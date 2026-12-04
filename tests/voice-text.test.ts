// What the voice assistant reads aloud: plain words, no markdown, ids, hidden markers or long numbers.
import assert from 'node:assert/strict';
import { describe, test } from 'node:test';
import { DETAILS_ON_SCREEN, LANG_NAMES, LANG_TAGS, VOICE_LANGS, cardSpoken, confirmPrompt, confirmWord, sentenceChunks, speakable } from '../shared/voiceText.ts';

const en = { lang: 'en' as const, names: true };
const enNoNames = { lang: 'en' as const, names: false };
const hi = { lang: 'hi' as const, names: true };
const mr = { lang: 'mr' as const, names: true };

describe('constants', () => {
  test('languages, tags and names line up', () => {
    assert.deepEqual([...VOICE_LANGS], ['en', 'hi', 'mr']);
    assert.deepEqual(LANG_TAGS, { en: 'en-IN', hi: 'hi-IN', mr: 'mr-IN' });
    assert.equal(LANG_NAMES.en, 'English');
    assert.equal(LANG_NAMES.hi, 'हिन्दी');
    assert.equal(LANG_NAMES.mr, 'मराठी');
  });
});

describe('speakable: empty and plain input', () => {
  test('empty, blank and missing text give an empty string', () => {
    assert.equal(speakable('', en), '');
    assert.equal(speakable('   \n\n  ', en), '');
    assert.equal(speakable(undefined as unknown as string, en), '');
  });
  test('a plain short answer is kept as it is', () => {
    assert.equal(speakable('You have 3 follow-ups today.', en), 'You have 3 follow-ups today.');
  });
  test('only hidden markers gives nothing to say', () => {
    assert.equal(speakable('[number hidden]', en), '');
  });
  test('whitespace is collapsed and a full stop added', () => {
    assert.equal(speakable('You have   3\tfollow-ups   today', en), 'You have 3 follow-ups today.');
  });
  test('CRLF line endings are handled', () => {
    assert.equal(speakable('First line\r\nsecond line.', en), 'First line second line.');
  });
});

describe('speakable: markdown', () => {
  test('bold, italics, underline, strike and inline code marks are removed', () => {
    assert.equal(speakable('**Rahul** has a __site visit__ at `11:00`, *today*. ~~Old~~', en), 'Rahul has a site visit at 11:00, today. Old.');
  });
  test('headings become sentences', () => {
    assert.equal(speakable('## Today\nYou have 2 visits.', en), 'Today. You have 2 visits.');
  });
  test('links keep their words, bare URLs are dropped', () => {
    const out = speakable('See [the brochure](https://example.com/b.pdf) or visit https://archstone.in/x?y=1 now.', en);
    assert.equal(out, 'See the brochure or visit now.');
    assert.doesNotMatch(out, /http|www|\.pdf/);
  });
  test('www addresses are dropped', () => {
    assert.equal(speakable('Open www.example.com today.', en), 'Open today.');
  });
  test('code fences are not read and count as details', () => {
    const out = speakable('Here is the message.\n```\nHello sir, call 98\n```', en);
    assert.equal(out, `Here is the message. ${DETAILS_ON_SCREEN.en}`);
  });
  test('tables are dropped and count as details', () => {
    const out = speakable('Your top projects:\n\n| Project | Leads |\n|---|---|\n| Skyline | 12 |', en);
    assert.equal(out, `Your top projects. ${DETAILS_ON_SCREEN.en}`);
    assert.doesNotMatch(out, /\||Skyline/);
  });
  test('blockquote marks and horizontal rules are removed', () => {
    assert.equal(speakable('> Price is too high\n\n---', en), 'Price is too high.');
  });
  test('no stray symbols survive', () => {
    const out = speakable('Leads -> 5 | hot = 2 & warm {3} <ok> @team ^', en);
    assert.doesNotMatch(out, /[|=<>{}@^#*`_]/);
    assert.match(out, /and/);
  });
  test('emojis are removed', () => {
    assert.equal(speakable('Great work 🎉🔥 today!', en), 'Great work today!');
  });
});

describe('speakable: lists', () => {
  test('a list after the opening sentence is left on screen', () => {
    const out = speakable('You have 3 hot leads.\n- Rahul Sharma (#12)\n- Priya (#13)\n- Amit (#14)', en);
    assert.equal(out, `You have 3 hot leads. ${DETAILS_ON_SCREEN.en}`);
  });
  test('a numbered list after a blank line is left on screen', () => {
    const out = speakable('Here is the plan.\n\n1. Call Rahul\n2) Send brochure', en);
    assert.equal(out, `Here is the plan. ${DETAILS_ON_SCREEN.en}`);
  });
  test('paragraphs after a list are left on screen', () => {
    const out = speakable('Two visits today.\n- A\n- B\n\nAlso call Priya.', en);
    assert.equal(out, `Two visits today. ${DETAILS_ON_SCREEN.en}`);
    assert.doesNotMatch(out, /Priya/);
  });
  test('an answer that is only a list reads the items, without markers', () => {
    const out = speakable('- Rahul Sharma: visit at 11\n* Priya Patel: call back\n• Amit: booked', en);
    assert.equal(out, 'Rahul Sharma: visit at 11. Priya Patel: call back. Amit: booked.');
  });
  test('a list-only answer that is too long is cut and points to the screen', () => {
    const items = Array.from({ length: 30 }, (_, i) => `- Lead number ${i + 1} needs a call back today`).join('\n');
    const out = speakable(items, { ...en, maxChars: 120 });
    assert.ok(out.endsWith(DETAILS_ON_SCREEN.en));
    assert.ok(out.length <= 120 + 1 + DETAILS_ON_SCREEN.en.length);
    assert.doesNotMatch(out, /^-|\s-\s/);
  });
  test('several opening paragraphs are all spoken when short', () => {
    assert.equal(speakable('First point.\n\nSecond point.', en), 'First point. Second point.');
  });
});

describe('speakable: lead ids', () => {
  test('with names: the id is removed and the name kept', () => {
    assert.equal(speakable('Call Rahul Sharma (#123) today.', en), 'Call Rahul Sharma today.');
  });
  test('without names: "Name (#123)" becomes "lead 123"', () => {
    const out = speakable('Rahul Sharma (#123) wants a visit.', enNoNames);
    assert.equal(out, 'lead 123 wants a visit.');
    assert.doesNotMatch(out, /Rahul|Sharma/);
  });
  test('without names: a leading verb such as "Call" is kept', () => {
    assert.equal(speakable('Call Rahul Sharma (#123) today.', enNoNames), 'Call lead 123 today.');
    assert.equal(speakable('Ask Priya (#5) and Meet Amit Shah (#6).', enNoNames), 'Ask lead 5 and Meet lead 6.');
  });
  test('without names: up to three Latin capitalised words are replaced', () => {
    const out = speakable('Next is Rahul Kumar Sharma (#7).', enNoNames);
    assert.equal(out, 'Next is lead 7.');
  });
  test('without names: Devanagari names are replaced', () => {
    const out = speakable('राहुल शर्मा (#45) को आज कॉल करें।', { lang: 'hi', names: false });
    assert.equal(out, 'लीड 45 को आज कॉल करें।');
    assert.doesNotMatch(out, /राहुल|शर्मा/);
  });
  test('without names: Marathi sentence with a Devanagari name', () => {
    const out = speakable('प्रिया पाटील (#9) ची भेट उद्या आहे.', { lang: 'mr', names: false });
    assert.equal(out, 'लीड 9 ची भेट उद्या आहे.');
  });
  test('with names: Devanagari name keeps, id goes', () => {
    assert.equal(speakable('राहुल शर्मा (#45) को कॉल करें।', hi), 'राहुल शर्मा को कॉल करें।');
  });
  test('a bare #id is read as "lead id", never "hash"', () => {
    assert.equal(speakable('Open #88 next.', en), 'Open lead 88 next.');
    assert.equal(speakable('Flat #304 is free.', en), 'Flat 304 is free.', 'not a lead');
    assert.doesNotMatch(speakable('Open #88 next.', en), /#/);
  });
  test('several ids in one bracket are removed', () => {
    assert.equal(speakable('Duplicates (#1, #2) were found.', en), 'Duplicates were found.');
  });
});

describe('speakable: hidden markers', () => {
  test('the three scrubber markers are dropped', () => {
    const out = speakable('Phone [number hidden], email [email hidden], PAN [ID hidden].', en);
    assert.doesNotMatch(out, /hidden|\[|\]/);
  });
  test('any [... hidden] marker is dropped, case-insensitive', () => {
    assert.doesNotMatch(speakable('His [Aadhaar Hidden] is on file.', en), /hidden/i);
  });
  test('[blank] placeholders lose their brackets', () => {
    assert.equal(speakable('Offer valid till [blank].', en), 'Offer valid till blank.');
  });
});

describe('speakable: money', () => {
  test('₹ 85 L, 85 L and ₹85L become "85 lakh"', () => {
    assert.equal(speakable('Budget ₹ 85 L.', en), 'Budget 85 lakh.');
    assert.equal(speakable('Budget 85 L.', en), 'Budget 85 lakh.');
    assert.equal(speakable('Budget ₹85L.', en), 'Budget 85 lakh.');
    assert.equal(speakable('Budget ₹ 92.5 L.', en), 'Budget 92.5 lakh.');
  });
  test('Cr becomes crore', () => {
    assert.equal(speakable('Total ₹ 1.2 Cr booked.', en), 'Total 1.2 crore booked.');
    assert.equal(speakable('Total 3 Cr.', en), 'Total 3 crore.');
  });
  test('ranges read with "to"', () => {
    assert.equal(speakable('Range ₹ 80–90 L.', en), 'Range 80 to 90 lakh.');
  });
  test('a rupee amount and a lone ₹ read as rupees', () => {
    assert.equal(speakable('Token ₹ 50,000 paid.', en), 'Token 50,000 rupees paid.');
    assert.equal(speakable('Prices in ₹.', en), 'Prices in rupees.');
    assert.doesNotMatch(speakable('₹ ₹', en), /₹/);
  });
  test('Hindi and Marathi use their own words', () => {
    assert.equal(speakable('बजट ₹ 85 L है।', hi), 'बजट 85 लाख है।');
    assert.equal(speakable('कुल ₹ 2 Cr।', hi), 'कुल 2 करोड़।');
    assert.equal(speakable('बजेट ₹ 2 Cr आहे.', mr), 'बजेट 2 कोटी आहे.');
  });
  test('words that only start with L are untouched', () => {
    assert.equal(speakable('5 Leads came in.', en), '5 Leads came in.');
  });
});

describe('speakable: long numbers (defence in depth)', () => {
  test('ten or more digits are never spoken', () => {
    for (const n of ['9876543210', '+91 98765 43210', '98765-43210', '1234 5678 9012', '123456789012345']) {
      const out = speakable(`Number ${n} is on file.`, en);
      assert.doesNotMatch(out, /\d{4,}|\d[\d\s-]{9,}/, `${n} -> ${out}`);
    }
  });
  test('Devanagari digit runs are dropped too', () => {
    assert.doesNotMatch(speakable('नंबर ९८७६५४३२१० है।', hi), /[०-९]{5,}/);
  });
  test('dates and short numbers are kept', () => {
    assert.equal(speakable('Visit on 2026-12-05 at 11:30 IST.', en), 'Visit on 5 December 2026 at 11:30.');
    assert.equal(speakable('Visit on 05/12/2026.', en), 'Visit on 05/12/2026.');
    assert.equal(speakable('You have 42 leads.', en), 'You have 42 leads.');
  });
  test('ISO dates use the reply language', () => {
    assert.equal(speakable('भेट 2026-12-05 को है।', hi), 'भेट 5 दिसंबर 2026 को है।');
    assert.equal(speakable('भेट 2026-01-31 ला आहे.', mr), 'भेट 31 जानेवारी 2026 ला आहे.');
  });
});

describe('speakable: length and the details line', () => {
  const long = 'You have five site visits planned for today across three projects. '
    + 'The first one is at eleven in the morning at Skyline Towers. '
    + 'Two of them need a cab booked before noon. '
    + 'Priya should confirm the last visit by evening.';

  // Release G: the default limit went from 400 to 700 characters, so a whole short answer is read.
  test('default limit is 700 characters', () => {
    const para = Array.from({ length: 40 }, (_, i) => `This is sentence ${i + 1}.`).join(' ');
    const out = speakable(para, en);
    const body = out.replace(` ${DETAILS_ON_SCREEN.en}`, '');
    assert.ok(body.length <= 700);
    assert.ok(body.length > 400, 'more than the old 400');
    assert.ok(out.endsWith(DETAILS_ON_SCREEN.en));
  });
  test('cuts at a sentence end within maxChars', () => {
    const out = speakable(long, { ...en, maxChars: 140 });
    assert.equal(out, `You have five site visits planned for today across three projects. The first one is at eleven in the morning at Skyline Towers. ${DETAILS_ON_SCREEN.en}`);
  });
  test('questions and exclamations are sentence ends', () => {
    const out = speakable('Should I check visits? Yes! Then call Rahul about the price and the parking and the floor.', { ...en, maxChars: 40 });
    assert.equal(out, `Should I check visits? Yes! ${DETAILS_ON_SCREEN.en}`);
  });
  test('a decimal point is not a sentence end', () => {
    const out = speakable('Budget is 92.5 lakh for this flat and the buyer wants a discount of two percent.', { ...en, maxChars: 40 });
    assert.doesNotMatch(out, /^Budget is 92\.$/);
    assert.ok(out.endsWith(DETAILS_ON_SCREEN.en));
  });
  test('Hindi danda is a sentence end and the Hindi line is used', () => {
    const text = 'आज आपकी पाँच साइट विज़िट हैं। पहली विज़िट ग्यारह बजे है। बाकी विज़िट दोपहर के बाद हैं और सबके लिए कैब चाहिए।';
    const out = speakable(text, { ...hi, maxChars: 60 });
    assert.equal(out, `आज आपकी पाँच साइट विज़िट हैं। पहली विज़िट ग्यारह बजे है। ${DETAILS_ON_SCREEN.hi}`);
  });
  test('the Marathi line is used for Marathi', () => {
    const out = speakable('आज तीन भेटी आहेत.\n- अ\n- ब', mr);
    assert.equal(out, `आज तीन भेटी आहेत. ${DETAILS_ON_SCREEN.mr}`);
    assert.equal(DETAILS_ON_SCREEN.mr, 'बाकी माहिती स्क्रीनवर आहे.');
    assert.equal(DETAILS_ON_SCREEN.hi, 'बाकी जानकारी स्क्रीन पर है।');
    assert.equal(DETAILS_ON_SCREEN.en, 'The details are on screen.');
  });
  test('one very long sentence is cut at a word and still ends cleanly', () => {
    const text = `This ${'very '.repeat(150)}long sentence never ends`;
    const out = speakable(text, { ...en, maxChars: 100 });
    const body = out.replace(` ${DETAILS_ON_SCREEN.en}`, '');
    assert.ok(body.length <= 101);
    assert.match(body, /very\.$/);
    assert.ok(out.endsWith(DETAILS_ON_SCREEN.en));
  });
  test('nothing left out means no details line', () => {
    assert.doesNotMatch(speakable('Short answer.', en), /screen/);
  });
  test('only a table gives just the details line', () => {
    assert.equal(speakable('| a | b |\n|---|---|\n| 1 | 2 |', en), DETAILS_ON_SCREEN.en);
  });
});

describe('speakable: a realistic reply', () => {
  test('mixed reply reads well', () => {
    const reply = [
      'You have **3 hot leads** today; Rahul Sharma (#123) has the biggest budget at ₹ 1.2 Cr.',
      '',
      '- **Rahul Sharma (#123)** — ₹ 1.2 Cr, phone [number hidden]',
      '- Priya Patel (#124) — ₹ 85 L',
    ].join('\n');
    assert.equal(speakable(reply, en), `You have 3 hot leads today; Rahul Sharma has the biggest budget at 1.2 crore. ${DETAILS_ON_SCREEN.en}`);
    assert.equal(speakable(reply, enNoNames), `You have 3 hot leads today; lead 123 has the biggest budget at 1.2 crore. ${DETAILS_ON_SCREEN.en}`);
  });
});

describe('speakable: review fixes', () => {
  test('"Cr." at the end of a sentence keeps the sentence end', () => {
    assert.equal(speakable('Budget is ₹1.5 Cr. He is hot.', en), 'Budget is 1.5 crore. He is hot.');
    assert.equal(speakable('Budget is 1.5 Cr. Next step is a visit.', { ...en, maxChars: 40 }), `Budget is 1.5 crore. ${DETAILS_ON_SCREEN.en}`);
    assert.equal(speakable('Total ₹ 1.2 Cr. booked so far.', en), 'Total 1.2 crore booked so far.');
    assert.equal(speakable('बजट 2 Cr. का है।', hi), 'बजट 2 करोड़ का है।');
    assert.equal(speakable('बजेट 2 Cr. पुढे भेट आहे.', mr), 'बजेट 2 कोटी. पुढे भेट आहे.');
  });
  test('without names: common Hindi words before a Devanagari name are kept', () => {
    const hiNoNames = { lang: 'hi' as const, names: false };
    assert.equal(speakable('आज राहुल शर्मा (#12) को कॉल करें।', hiNoNames), 'आज लीड 12 को कॉल करें।');
    assert.equal(speakable('कल की मीटिंग राहुल (#12) के साथ है।', hiNoNames), 'कल की मीटिंग लीड 12 के साथ है।');
  });
  test('"lead #12" is not read as "lead lead 12"', () => {
    assert.equal(speakable('Lead #12 is hot. Call lead #45 today.', en), 'Lead 12 is hot. Call lead 45 today.');
    assert.equal(speakable('लीड #12 गर्म है।', hi), 'लीड 12 गर्म है।');
    assert.equal(speakable('Rahul Sharma (lead #12) is hot.', en), 'Rahul Sharma is hot.');
  });
  test('without names: other id forms do not let the name through', () => {
    for (const s of ['Rahul Sharma (#12, #13) has two enquiries.', 'Rahul Sharma (lead #12) has two enquiries.',
      'Rahul Sharma [#12] has two enquiries.', 'Rahul Kumar Sharma Patil (#12) has two enquiries.']) {
      const out = speakable(s, enNoNames);
      assert.doesNotMatch(out, /Rahul|Kumar|Sharma|Patil|lead lead/, `${s} -> ${out}`);
      assert.match(out, /^lead 12\b/, `${s} -> ${out}`);
    }
    assert.equal(speakable('Lead Rahul (#12) is hot.', enNoNames), 'Lead 12 is hot.');
  });
  test('a phone number written in digit pairs is not kept as a date', () => {
    const out = speakable('Phone 98-76-54-32-10 and 98.76.54.32.10 and 98/76/54/32/10.', en);
    assert.doesNotMatch(out, /\d/, out);
    assert.equal(speakable('Visit on 05/12/2026 and 06.12.2026.', en), 'Visit on 05/12/2026 and 06.12.2026.');
  });
  test('abbreviations such as Dr. are not sentence ends', () => {
    const out = speakable('Please call Dr. Mehta tomorrow morning about the site visit and the revised payment plan for the flat.', { ...en, maxChars: 60 });
    assert.doesNotMatch(out, /^Please call Dr\. The details/);
    assert.match(out, /^Please call Dr\. Mehta/);
    assert.deepEqual(sentenceChunks('Dr. Mehta wants a flat. ok', 20), ['Dr. Mehta wants a', 'flat. ok']);
    assert.deepEqual(sentenceChunks('Flat No. 504 is free, e.g. for Mr. Shah. Yes.', 200), ['Flat No. 504 is free, e.g. for Mr. Shah. Yes.']);
    assert.equal(speakable('Is it booked? No. Call later about the flat and the parking and the loan.', { ...en, maxChars: 40 }), `Is it booked? No. ${DETAILS_ON_SCREEN.en}`);
  });
  test('a heading followed by a list reads the heading and the items', () => {
    assert.equal(speakable('## Follow-ups\n- Rahul (#12)\n- Priya (#13)', en), 'Follow-ups. Rahul. Priya.');
  });
  test('hidden markers before a list do not hide the list items', () => {
    assert.equal(speakable('[number hidden]\n- Rahul: visit\n- Priya: call', en), 'Rahul: visit. Priya: call.');
  });
  test('a table without outer pipes is not read out', () => {
    assert.equal(speakable('Name | Stage\n---|---\nRahul | Hot', en), DETAILS_ON_SCREEN.en);
    assert.equal(speakable('Your leads:\nName | Stage\n:--- | ---:\nRahul | Hot', en), `Your leads. ${DETAILS_ON_SCREEN.en}`);
  });
});

describe('sentenceChunks', () => {
  test('empty input gives no chunks', () => {
    assert.deepEqual(sentenceChunks(''), []);
    assert.deepEqual(sentenceChunks('   '), []);
  });
  test('short text is one chunk', () => {
    assert.deepEqual(sentenceChunks('Hello there. How are you?'), ['Hello there. How are you?']);
  });
  test('sentences are packed up to the limit', () => {
    const chunks = sentenceChunks('One two three. Four five six. Seven eight nine.', 30);
    assert.deepEqual(chunks, ['One two three. Four five six.', 'Seven eight nine.']);
  });
  test('every chunk respects the limit', () => {
    const text = Array.from({ length: 40 }, (_, i) => `Sentence number ${i} is here.`).join(' ');
    const chunks = sentenceChunks(text, 80);
    assert.ok(chunks.length > 1);
    for (const c of chunks) assert.ok(c.length <= 80, c);
    assert.equal(chunks.join(' '), text);
  });
  test('splits on the Hindi danda', () => {
    const chunks = sentenceChunks('पहला वाक्य यहाँ है। दूसरा वाक्य यहाँ है। तीसरा वाक्य।', 25);
    assert.deepEqual(chunks, ['पहला वाक्य यहाँ है।', 'दूसरा वाक्य यहाँ है।', 'तीसरा वाक्य।']);
  });
  test('a long sentence splits at a comma first', () => {
    const text = 'Rahul wants a three bedroom flat on a high floor, Priya wants a garden view with parking';
    const chunks = sentenceChunks(text, 60);
    assert.equal(chunks[0], 'Rahul wants a three bedroom flat on a high floor,');
    for (const c of chunks) assert.ok(c.length <= 60);
  });
  test('a long sentence without commas splits at spaces', () => {
    const text = 'word '.repeat(60).trim();
    const chunks = sentenceChunks(text, 50);
    for (const c of chunks) {
      assert.ok(c.length <= 50);
      assert.doesNotMatch(c, /^\s|\s$/);
    }
    assert.equal(chunks.join(' '), text);
  });
  test('a single huge word is hard split', () => {
    const chunks = sentenceChunks('x'.repeat(130), 50);
    assert.deepEqual(chunks.map((c) => c.length), [50, 50, 30]);
  });
  test('default limit keeps chunks short for browser voices', () => {
    const text = Array.from({ length: 30 }, () => 'This is a fairly normal sentence to read.').join(' ');
    for (const c of sentenceChunks(text)) assert.ok(c.length <= 180);
  });
  test('a decimal number is not split', () => {
    assert.deepEqual(sentenceChunks('Budget is 92.5 lakh. Done.', 20), ['Budget is 92.5 lakh.', 'Done.']);
  });
});

describe('confirmWord: a spoken yes or no for a change card', () => {
  test('plain English yes and no, with punctuation, case and spaces ignored', () => {
    for (const t of ['yes', 'Yes.', '  YES!  ', 'yes please', 'Yes, confirm', 'confirm', 'confirm it', 'go ahead', 'Yes, go ahead.', 'do it', 'yes do it']) {
      assert.equal(confirmWord(t, 'en'), 'yes', t);
    }
    for (const t of ['no', 'No.', 'no thanks', 'No, thanks!', 'cancel', 'cancel it', "don't", 'Don’t', 'do not', 'stop']) {
      assert.equal(confirmWord(t, 'en'), 'no', t);
    }
  });
  test('Hindi in Devanagari and romanised; English is understood too', () => {
    for (const t of ['हाँ', 'हां', 'हाँ जी', 'जी हाँ', 'हाँ, कर दो।', 'कर दो', 'haan', 'Haan ji', 'kar do', 'yes']) assert.equal(confirmWord(t, 'hi'), 'yes', t);
    for (const t of ['नहीं', 'नहीं।', 'ना', 'मत करो', 'रहने दो', 'कैंसल', 'रद्द करो', 'nahi', 'mat karo', 'no']) assert.equal(confirmWord(t, 'hi'), 'no', t);
  });
  test('Marathi in Devanagari and romanised', () => {
    for (const t of ['हो', 'होय', 'हो करा', 'करा', 'ho', 'Hoy', 'yes']) assert.equal(confirmWord(t, 'mr'), 'yes', t);
    for (const t of ['नाही', 'नको', 'नको करू', 'रद्द करा', 'nahi', 'nako', 'cancel']) assert.equal(confirmWord(t, 'mr'), 'no', t);
  });
  test('unclear answers are never taken as yes', () => {
    for (const t of ['ok', 'okay', 'OK.', 'hmm', 'theek hai', 'ठीक है', 'yes but tomorrow', 'yes no', 'no yes', 'say yes to go ahead, or no to cancel.', 'yeah', 'sure', '', '   ', '[inaudible]']) {
      assert.equal(confirmWord(t, 'en'), null, t);
      assert.equal(confirmWord(t, 'hi'), null, t);
      assert.equal(confirmWord(t, 'mr'), null, t);
    }
    // Hindi "ना" as a tag word ("please do it") and Marathi bare "हा" ("this").
    assert.equal(confirmWord('कर दो ना', 'hi'), null);
    assert.equal(confirmWord('हा', 'mr'), null);
    assert.equal(confirmWord('हा', 'hi'), null);
    assert.equal(confirmWord(undefined as unknown as string, 'en'), null);
  });
  test('words of another Indian language are not mixed in: Marathi "हो" is not a Hindi yes', () => {
    assert.equal(confirmWord('हो', 'hi'), null);
    assert.equal(confirmWord('हाँ', 'mr'), null);
    assert.equal(confirmWord('हो', 'en'), null);
  });
  test('notes such as [inaudible] around an answer are dropped', () => {
    assert.equal(confirmWord('[inaudible] yes', 'en'), 'yes');
    assert.equal(confirmWord('(noise) नहीं', 'hi'), 'no');
  });
});

describe('confirmPrompt and cardSpoken', () => {
  test('the prompt in each language', () => {
    assert.equal(confirmPrompt('en'), 'Say yes to go ahead, or no to cancel.');
    assert.match(confirmPrompt('hi'), /हाँ/);
    assert.match(confirmPrompt('hi'), /नहीं/);
    assert.match(confirmPrompt('mr'), /हो/);
    assert.match(confirmPrompt('mr'), /नाही/);
    // The prompt itself, heard back by the microphone, is never an answer.
    for (const l of VOICE_LANGS) assert.equal(confirmWord(confirmPrompt(l), l), null, l);
  });
  test('a card summary is spoken without ids, hidden markers or long numbers', () => {
    const said = cardSpoken('Reassign Rahul Sharma (#123) [number hidden] to Priya Shah', 'en', true);
    assert.doesNotMatch(said, /#|123|hidden/);
    assert.match(said, /Rahul Sharma/);
    assert.match(said, /Priya Shah/);
    assert.equal(cardSpoken('Mark Ravi 9876543210 (#5) Hot', 'en', true).includes('9876543210'), false);
  });
});
